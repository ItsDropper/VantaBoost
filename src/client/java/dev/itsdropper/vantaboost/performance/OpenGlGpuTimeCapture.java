package dev.itsdropper.vantaboost.performance;

import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL33C;

import java.util.Arrays;

/**
 * Opt-in, non-blocking OpenGL GPU timestamp capture.
 *
 * Timestamp query results are polled only after GL_QUERY_RESULT_AVAILABLE is
 * true. The capture never waits for the GPU. It intentionally refuses to
 * label an unknown alternate renderer as OpenGL GPU timing.
 */
public final class OpenGlGpuTimeCapture {
    private static final boolean ENABLED = Boolean.getBoolean("vantaboost.profileGpuTime");
    private static final int QUERY_SLOTS = 128;
    private static final int MAX_SAMPLES = 600_000;

    private static final int[] START_QUERIES = new int[QUERY_SLOTS];
    private static final int[] END_QUERIES = new int[QUERY_SLOTS];
    private static final boolean[] PENDING = new boolean[QUERY_SLOTS];
    private static final int[] FRAME_INDICES = new int[QUERY_SLOTS];
    private static final long[] GENERATIONS = new long[QUERY_SLOTS];
    private static final long[] FRAME_TIMES_NANOS = new long[MAX_SAMPLES];

    private static boolean initialized;
    private static boolean unsupported;
    private static boolean recording;
    private static int activeSlot = -1;
    private static int droppedFrames;
    private static long generation;
    private static String backendStatus = ENABLED ? "waiting_for_capture" : "disabled";

    private OpenGlGpuTimeCapture() {
    }

    public static void start() {
        if (!ENABLED) {
            return;
        }

        generation++;
        Arrays.fill(FRAME_TIMES_NANOS, 0L);
        droppedFrames = 0;
        recording = true;
        backendStatus = initialized ? "OpenGL 3.3 timestamp queries" : "initializing";
    }

    /**
     * Called at the beginning of each runTick. Pending results are polled
     * first; no query result is requested until the driver marks it available.
     */
    public static void beginFrame(int frameIndex, boolean render) {
        if (!ENABLED || (!recording && !initialized)) {
            return;
        }

        if (!ensureInitialized()) {
            return;
        }

        pollPending();
        if (!recording || !render || activeSlot >= 0) {
            return;
        }

        int slot = findFreeSlot();
        if (slot < 0) {
            droppedFrames++;
            return;
        }

        try {
            GL33C.glQueryCounter(START_QUERIES[slot], GL33C.GL_TIMESTAMP);
            FRAME_INDICES[slot] = frameIndex;
            GENERATIONS[slot] = generation;
            activeSlot = slot;
        } catch (IllegalStateException exception) {
            unsupported = true;
            recording = false;
            backendStatus = "unsupported: OpenGL context was lost during capture";
        }
    }

    /** Closes the timestamp pair even if F8 stopped capture during this frame. */
    public static void endFrame() {
        if (activeSlot < 0 || !initialized) {
            return;
        }

        try {
            GL33C.glQueryCounter(END_QUERIES[activeSlot], GL33C.GL_TIMESTAMP);
            PENDING[activeSlot] = true;
        } catch (IllegalStateException exception) {
            unsupported = true;
            recording = false;
            backendStatus = "unsupported: OpenGL context was lost during capture";
        } finally {
            activeSlot = -1;
        }
    }

    public static void stop() {
        recording = false;
        pollPending();
    }

    public static Snapshot snapshot(int frameCount) {
        if (!ENABLED) {
            return new Snapshot("disabled", 0, 0, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
        }
        pollPending();

        int limit = Math.max(0, Math.min(frameCount, FRAME_TIMES_NANOS.length));
        long[] samples = new long[limit];
        int count = 0;
        for (int i = 0; i < limit; i++) {
            long value = FRAME_TIMES_NANOS[i];
            if (value > 0L) {
                samples[count++] = value;
            }
        }

        long[] sorted = Arrays.copyOf(samples, count);
        Arrays.sort(sorted);

        double averageMs = Double.NaN;
        double p50Ms = Double.NaN;
        double p95Ms = Double.NaN;
        double p99Ms = Double.NaN;
        if (count > 0) {
            long total = 0L;
            for (long sample : sorted) {
                total += sample;
            }
            averageMs = total / (double) count / 1_000_000.0;
            p50Ms = percentileMs(sorted, 0.50);
            p95Ms = percentileMs(sorted, 0.95);
            p99Ms = percentileMs(sorted, 0.99);
        }

        return new Snapshot(
                backendStatus,
                count,
                droppedFrames,
                averageMs,
                p50Ms,
                p95Ms,
                p99Ms
        );
    }

    public static long frameTimeNanos(int frameIndex) {
        if (frameIndex < 0 || frameIndex >= FRAME_TIMES_NANOS.length) {
            return 0L;
        }
        return FRAME_TIMES_NANOS[frameIndex];
    }

    private static boolean ensureInitialized() {
        if (initialized) {
            return true;
        }
        if (unsupported) {
            return false;
        }

        // These renderers may use Vulkan. Presence alone does not prove which
        // backend is selected, so do not report GL timestamps as Vulkan timing.
        FabricLoader loader = FabricLoader.getInstance();
        if (loader.isModLoaded("polydium") || loader.isModLoaded("vulkanmod")) {
            unsupported = true;
            backendStatus = "unsupported: alternate renderer installed; active backend is not exposed";
            return false;
        }

        try {
            if (!GL.getCapabilities().OpenGL33) {
                unsupported = true;
                backendStatus = "unsupported: OpenGL 3.3 timestamp queries unavailable";
                return false;
            }

            for (int i = 0; i < QUERY_SLOTS; i++) {
                START_QUERIES[i] = GL15C.glGenQueries();
                END_QUERIES[i] = GL15C.glGenQueries();
            }
        } catch (IllegalStateException exception) {
            backendStatus = "waiting_for_current_OpenGL_context";
            return false;
        }

        initialized = true;
        backendStatus = "OpenGL 3.3 timestamp queries";
        return true;
    }

    private static void pollPending() {
        if (!initialized) {
            return;
        }

        try {
            for (int i = 0; i < QUERY_SLOTS; i++) {
                if (!PENDING[i]
                        || GL15C.glGetQueryObjecti(END_QUERIES[i], GL15C.GL_QUERY_RESULT_AVAILABLE) == 0) {
                    continue;
                }

                long start = GL33C.glGetQueryObjectui64(START_QUERIES[i], GL15C.GL_QUERY_RESULT);
                long end = GL33C.glGetQueryObjectui64(END_QUERIES[i], GL15C.GL_QUERY_RESULT);
                int frameIndex = FRAME_INDICES[i];

                if (GENERATIONS[i] == generation
                        && frameIndex >= 0
                        && frameIndex < FRAME_TIMES_NANOS.length
                        && end > start) {
                    FRAME_TIMES_NANOS[frameIndex] = end - start;
                }

                PENDING[i] = false;
            }
        } catch (IllegalStateException exception) {
            unsupported = true;
            recording = false;
            backendStatus = "unsupported: OpenGL context was lost while polling queries";
        }
    }

    private static int findFreeSlot() {
        for (int i = 0; i < QUERY_SLOTS; i++) {
            if (!PENDING[i] && i != activeSlot) {
                return i;
            }
        }
        return -1;
    }

    private static double percentileMs(long[] sorted, double percentile) {
        int index = Math.max(0, Math.min(sorted.length - 1,
                (int) Math.ceil(sorted.length * percentile) - 1));
        return sorted[index] / 1_000_000.0;
    }

    public record Snapshot(
            String backend,
            int sampleCount,
            int droppedFrames,
            double averageMs,
            double p50Ms,
            double p95Ms,
            double p99Ms
    ) {
    }
}
