package dev.itsdropper.vantaboost.performance;

import dev.itsdropper.vantaboost.VantaBoost;
import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.platform.InputConstants;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;

/**
 * F8-controlled, fixed-capacity client frame-loop capture.
 *
 * Samples the wall-clock duration of rendered Minecraft.runTick(true) calls.
 * Optional OpenGL GPU timestamps are collected separately by OpenGlGpuTimeCapture.
 * CPU frame sampling uses a preallocated primitive array.
 */
public final class FrameTimeCapture {
    private static final int MAX_SAMPLES = 600_000;
    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private static final long[] FRAME_TIMES_NANOS = new long[MAX_SAMPLES];
    private static final boolean GPU_TIME_ENABLED = Boolean.getBoolean("vantaboost.profileGpuTime");

    private static boolean capturing;
    private static int sampleCount;

    private FrameTimeCapture() {
    }

    /**
     * Starts or stops capture from the keyboard event callback. Repeat
     * events are ignored, and no keyboard polling is added to the frame loop.
     */
    public static void onKeyEvent(int key, int action) {
        if (key != InputConstants.KEY_F8 || action != InputConstants.PRESS) {
            return;
        }

        if (capturing) {
            stopAndWrite();
        } else {
            start();
        }
    }

    /** Returns the timestamp used to measure this rendered frame, or zero. */
    public static long beginFrame(boolean render) {
        if (GPU_TIME_ENABLED) {
            OpenGlGpuTimeCapture.beginFrame(sampleCount, render);
        }
        return capturing && render ? System.nanoTime() : 0L;
    }

    public static void endFrame(long frameStartNanos) {
        if (GPU_TIME_ENABLED) {
            OpenGlGpuTimeCapture.endFrame();
        }
        if (!capturing || frameStartNanos == 0L) {
            return;
        }

        long elapsed = Math.max(1L, System.nanoTime() - frameStartNanos);
        FRAME_TIMES_NANOS[sampleCount++] = elapsed;

        if (sampleCount == MAX_SAMPLES) {
            VantaBoost.LOGGER.info("VantaBoost frame capture reached its {} sample limit.", MAX_SAMPLES);
            stopAndWrite();
        }
    }

    private static void start() {
        sampleCount = 0;
        if (GPU_TIME_ENABLED) {
            OpenGlGpuTimeCapture.start();
        }
        capturing = true;
        VantaBoost.LOGGER.info(
                "VantaBoost frame capture started. Press F8 again to save. " +
                        "Entity occlusion={}, block-entity occlusion={}, particle diagnostics={}, GPU timing={}",
                isEnabled("Entity"), isEnabled("BlockEntity"),
                Boolean.getBoolean("vantaboost.profileParticleExtraction"), GPU_TIME_ENABLED);
    }

    private static void stopAndWrite() {
        if (!capturing) {
            return;
        }

        capturing = false;
        if (GPU_TIME_ENABLED) {
            OpenGlGpuTimeCapture.stop();
        }
        if (sampleCount < 2) {
            VantaBoost.LOGGER.warn("VantaBoost frame capture discarded: only {} frame(s) were recorded.", sampleCount);
            return;
        }

        OpenGlGpuTimeCapture.Snapshot gpuSnapshot = OpenGlGpuTimeCapture.snapshot(sampleCount);
        long[] sorted = Arrays.copyOf(FRAME_TIMES_NANOS, sampleCount);
        Arrays.sort(sorted);

        long totalNanos = 0L;
        for (int i = 0; i < sampleCount; i++) {
            totalNanos += FRAME_TIMES_NANOS[i];
        }

        double averageFrameMs = totalNanos / (double) sampleCount / 1_000_000.0;
        double averageFps = 1_000.0 / averageFrameMs;
        double p50Ms = percentileMs(sorted, 0.50);
        double p95Ms = percentileMs(sorted, 0.95);
        double p99Ms = percentileMs(sorted, 0.99);
        int slowestCount = Math.max(1, (int) Math.ceil(sampleCount * 0.01));
        long slowestTotalNanos = 0L;
        for (int i = sampleCount - slowestCount; i < sampleCount; i++) {
            slowestTotalNanos += sorted[i];
        }
        double onePercentLowFps = 1_000_000_000.0
                / (slowestTotalNanos / (double) slowestCount);

        try {
            Path captureDirectory = Minecraft.getInstance().gameDirectory.toPath()
                    .resolve("VantaBoost")
                    .resolve("captures");
            Files.createDirectories(captureDirectory);

            String timestamp = LocalDateTime.now().format(FILE_TIME);
            String filename = "frame-capture-" + timestamp + ".csv";
            Path output = captureDirectory.resolve(filename);

            StringBuilder csv = new StringBuilder(sampleCount * 28 + 512);
            csv.append("# VantaBoost frame capture v1\n");
            csv.append("# measurement=wall-clock duration of rendered Minecraft.runTick(true)\n");
            csv.append("# gpu_timing_enabled=").append(GPU_TIME_ENABLED).append('\n');
            csv.append("# gpu_timing_backend=").append(gpuSnapshot.backend()).append('\n');
            csv.append("# gpu_sample_count=").append(gpuSnapshot.sampleCount()).append('\n');
            csv.append("# gpu_query_dropped_frames=").append(gpuSnapshot.droppedFrames()).append('\n');
            csv.append("# gpu_average_ms=").append(gpuSnapshot.averageMs()).append('\n');
            csv.append("# gpu_frame_time_p50_ms=").append(gpuSnapshot.p50Ms()).append('\n');
            csv.append("# gpu_frame_time_p95_ms=").append(gpuSnapshot.p95Ms()).append('\n');
            csv.append("# gpu_frame_time_p99_ms=").append(gpuSnapshot.p99Ms()).append('\n');
            csv.append("# entity_occlusion=").append(isEnabled("Entity")).append('\n');
            csv.append("# block_entity_occlusion=").append(isEnabled("BlockEntity")).append('\n');
            csv.append("# particle_diagnostics=")
                    .append(Boolean.getBoolean("vantaboost.profileParticleExtraction")).append('\n');
            csv.append("# java_version=").append(System.getProperty("java.version", "unknown")).append('\n');
            csv.append("# os=").append(System.getProperty("os.name", "unknown")).append('\n');
            csv.append("# sample_count=").append(sampleCount).append('\n');
            csv.append("# average_fps=").append(averageFps).append('\n');
            csv.append("# one_percent_low_fps=").append(onePercentLowFps).append('\n');
            csv.append("# frame_time_p50_ms=").append(p50Ms).append('\n');
            csv.append("# frame_time_p95_ms=").append(p95Ms).append('\n');
            csv.append("# frame_time_p99_ms=").append(p99Ms).append('\n');
            csv.append("frame,frame_time_ns,fps,gpu_frame_time_ns\n");

            for (int i = 0; i < sampleCount; i++) {
                long frameNanos = FRAME_TIMES_NANOS[i];
                csv.append(i + 1).append(',')
                        .append(frameNanos).append(',')
                        .append(1_000_000_000.0 / frameNanos)
                        .append(',');
                long gpuFrameNanos = OpenGlGpuTimeCapture.frameTimeNanos(i);
                if (gpuFrameNanos > 0L) {
                    csv.append(gpuFrameNanos);
                }
                csv.append('\n');
            }

            Files.writeString(output, csv, StandardCharsets.UTF_8);
            VantaBoost.LOGGER.info(
                    "VantaBoost frame capture saved: {} ({} frames, avg={} FPS, 1% low={} FPS, " +
                            "frame time p50/p95/p99={}/{}/{} ms, GPU samples={} backend={})",
                    output.toAbsolutePath(), sampleCount, format(averageFps),
                    format(onePercentLowFps), format(p50Ms), format(p95Ms), format(p99Ms),
                    gpuSnapshot.sampleCount(), gpuSnapshot.backend());
        } catch (IOException exception) {
            VantaBoost.LOGGER.error("Could not save VantaBoost frame capture.", exception);
        }
    }

    private static boolean isEnabled(String feature) {
        return Boolean.getBoolean("vantaboost.enable" + feature + "Occlusion")
                && !Boolean.getBoolean("vantaboost.disable" + feature + "Occlusion");
    }

    private static double percentileMs(long[] sorted, double percentile) {
        int index = Math.max(0, Math.min(sorted.length - 1,
                (int) Math.ceil(sorted.length * percentile) - 1));
        return sorted[index] / 1_000_000.0;
    }

    private static String format(double value) {
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }
}
