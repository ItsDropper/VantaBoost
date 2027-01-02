package dev.itsdropper.vantaboost.profile;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import javax.imageio.ImageIO;

import dev.itsdropper.vantaboost.entity.GpuEntities;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

/**
 * Loads a flat world full of mobs, armour stands and chests, then samples the render thread
 * and prints where its time goes. Lines start with PROFILE so they can be picked out of a CI log.
 */
@SuppressWarnings("UnstableApiUsage")
public final class SceneProfile implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("vantaboost.dhSmoke")) {
            System.out.println("PROFILE DH smoke: SceneProfile is entering a minimal world to complete its client game-test lifecycle");
            try (TestSingleplayerContext ignored = context.worldBuilder().create()) {
                context.waitTicks(2);
            }
            System.out.println("PROFILE DH smoke: SceneProfile lifecycle complete");
            return;
        }
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            world.getClientWorld().waitForChunksRender();
            populate(world.getServer());
            context.waitTicks(200);
            context.takeScreenshot("profile-scene");
            context.runOnClient(client -> System.out.println("PROFILE entities in client world: "
                    + client.level.getEntityCount()));
            context.runOnClient(client -> meshCapacity());
            context.runOnClient(client -> System.out.println("PROFILE graphics backend "
                    + com.mojang.blaze3d.systems.RenderSystem.getDevice().getBackendName()));
            compareEntityDrawing(context, world.getServer());
            // Two windows: the difference between them is the noise floor.
            measure(context, 1);
            measure(context, 2);
            record(context);
        }
    }

    private static void populate(TestServerContext server) {
        server.runCommand("time set noon");
        server.runCommand("gamerule doDaylightCycle false");
        server.runCommand("gamerule doMobSpawning false");
        server.runCommand("gamemode spectator @p");
        server.runCommand("execute as @p at @s run tp @s ~ ~4 ~ 0 15");
        for (int x = -10; x < 10; x++) {
            for (int z = 0; z < 20; z++) {
                String type = switch (Math.floorMod(x + z, 3)) {
                    case 0 -> "husk";
                    case 1 -> "cow";
                    default -> "armor_stand";
                };
                String data = type.equals("armor_stand")
                        ? "{equipment:{head:{id:\"iron_helmet\"},chest:{id:\"iron_chestplate\"}}}"
                        : "{NoAI:1b,PersistenceRequired:1b,Silent:1b}";
                server.runCommand("execute as @p at @s run summon " + type
                        + " ~" + x + " ~-4 ~" + (6 + z) + " " + data);
            }
        }
        server.runCommand("execute as @p at @s run fill ~-15 ~-4 ~28 ~15 ~1 ~28 chest");
        if (Boolean.getBoolean("vantaboost.profileWall")) {
            // The case entity culling is for: a solid wall between the camera and every mob.
            server.runCommand("execute as @p at @s run fill ~-20 ~-4 ~4 ~20 ~6 ~4 stone");
        }
    }

    /** The same frozen scene drawn both ways must look the same. */
    private static void compareEntityDrawing(ClientGameTestContext context, TestServerContext server) {
        boolean wanted = Boolean.getBoolean("vantaboost.gpuEntities");
        context.runOnClient(client -> client.options.hideGui = true);
        // Idle animations would otherwise move the mobs between screenshots.
        server.runCommand("tick freeze");
        GpuEntities.setEnabled(false);
        context.waitTicks(40);
        Path vanilla = context.takeScreenshot("entities-vanilla");
        long before = GpuEntities.instancesDrawn();
        GpuEntities.setEnabled(true);
        context.waitTicks(40);
        Path gpu = context.takeScreenshot("entities-gpu");
        System.out.println("PROFILE gpu instances drawn " + (GpuEntities.instancesDrawn() - before)
                + " failed=" + GpuEntities.failed());
        GpuEntities.setEnabled(false);
        context.waitTicks(40);
        Path vanillaAgain = context.takeScreenshot("entities-vanilla-again");
        difference("vanilla against vanilla", vanilla, vanillaAgain);
        difference("vanilla against gpu", vanilla, gpu);
        if (!wanted) sideBySide(vanilla, gpu);
        server.runCommand("tick unfreeze");
        GpuEntities.setEnabled(wanted);
        context.runOnClient(client -> client.options.hideGui = false);
    }

    /** Prints vanilla, instanced and a difference mask as one PNG, so it can be looked at from the log. */
    private static void sideBySide(Path left, Path right) {
        try {
            BufferedImage a = ImageIO.read(left.toFile());
            BufferedImage b = ImageIO.read(right.toFile());
            int w = a.getWidth();
            int h = a.getHeight();
            BufferedImage out = new BufferedImage(w, h * 3, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int p = a.getRGB(x, y);
                    int q = b.getRGB(x, y);
                    out.setRGB(x, y, p);
                    out.setRGB(x, y + h, q);
                    out.setRGB(x, y + 2 * h, (p & 0xF8F8F8) == (q & 0xF8F8F8) ? (p & 0xFEFEFE) >> 1 : 0xFF00FF);
                }
            }
            var bytes = new java.io.ByteArrayOutputStream();
            ImageIO.write(out, "png", bytes);
            String text = java.util.Base64.getEncoder().encodeToString(bytes.toByteArray());
            for (int i = 0; i < text.length(); i += 4000) {
                System.out.println("PROFILE png " + text.substring(i, Math.min(text.length(), i + 4000)));
            }
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void difference(String title, Path left, Path right) {
        try {
            BufferedImage a = ImageIO.read(left.toFile());
            BufferedImage b = ImageIO.read(right.toFile());
            int changed = 0;
            int large = 0;
            for (int y = 0; y < a.getHeight(); y++) {
                for (int x = 0; x < a.getWidth(); x++) {
                    int p = a.getRGB(x, y);
                    int q = b.getRGB(x, y);
                    int worst = 0;
                    for (int shift = 0; shift <= 16; shift += 8) {
                        worst = Math.max(worst, Math.abs(((p >> shift) & 255) - ((q >> shift) & 255)));
                    }
                    if (worst > 0) changed++;
                    if (worst > 8) large++;
                }
            }
            System.out.printf("PROFILE pixels %s: %d differ, %d by more than 8, of %d%n",
                    title, changed, large, a.getWidth() * a.getHeight());
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void meshCapacity() {
        try {
            Class<?> type = Class.forName("net.caffeinemc.mods.sodium.client.render.frapi.mesh.MutableMeshImpl");
            var data = type.getSuperclass().getDeclaredField("data");
            data.setAccessible(true);
            int[] array = (int[]) data.get(type.getDeclaredConstructor().newInstance());
            System.out.println("PROFILE item mesh starts with " + array.length + " ints");
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    /** CPU time and memory the render thread needs for 600 ticks, without the sampler running. */
    private static void measure(ClientGameTestContext context, int window) {
        long[] thread = new long[1];
        context.runOnClient(client -> thread[0] = Thread.currentThread().threadId());
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long cpu = threads.getThreadCpuTime(thread[0]);
        long bytes = threads.getThreadAllocatedBytes(thread[0]);
        context.waitTicks(600);
        System.out.printf("PROFILE window %d: render thread CPU %.0f ms, allocated %d MB%n", window,
                (threads.getThreadCpuTime(thread[0]) - cpu) / 1e6,
                (threads.getThreadAllocatedBytes(thread[0]) - bytes) >> 20);
    }

    private static void record(ClientGameTestContext context) {
        try (Recording recording = new Recording()) {
            recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(5));
            recording.enable("jdk.ObjectAllocationSample").with("throttle", "300/s").withStackTrace();
            recording.start();
            long started = System.nanoTime();
            context.waitTicks(600);
            double seconds = (System.nanoTime() - started) / 1e9;
            recording.stop();
            Path file = Files.createTempFile("vantaboost", ".jfr");
            recording.dump(file);
            System.out.printf("PROFILE 600 ticks took %.1f s%n", seconds);
            report(file);
        } catch (IOException error) {
            throw new IllegalStateException("Profile failed", error);
        }
    }

    private static void report(Path file) throws IOException {
        Map<String, Long> self = new HashMap<>();
        Map<String, Long> total = new HashMap<>();
        Map<String, Long> callers = new HashMap<>();
        Map<String, Long> allocated = new HashMap<>();
        Map<String, Long> allocatedBy = new HashMap<>();
        long samples = 0;
        for (RecordedEvent event : RecordingFile.readAllEvents(file)) {
            boolean sample = event.getEventType().getName().equals("jdk.ExecutionSample");
            var thread = event.getThread(sample ? "sampledThread" : "eventThread");
            if (thread == null || !"Render thread".equals(thread.getJavaName()) || event.getStackTrace() == null) {
                continue;
            }
            var frames = event.getStackTrace().getFrames();
            if (frames.isEmpty()) continue;
            if (sample) {
                samples++;
                self.merge(name(frames.get(0)), 1L, Long::sum);
                if (frames.size() > 2) {
                    callers.merge(name(frames.get(0)) + " <- " + name(frames.get(1)) + " <- " + name(frames.get(2)),
                            1L, Long::sum);
                }
                Set<String> seen = new HashSet<>();
                for (RecordedFrame frame : frames) {
                    if (seen.add(name(frame))) total.merge(name(frame), 1L, Long::sum);
                }
            } else {
                long weight = event.getLong("weight");
                allocated.merge(event.getClass("objectClass").getName(), weight, Long::sum);
                allocatedBy.merge(name(frames.get(0)), weight, Long::sum);
            }
        }
        System.out.println("PROFILE render thread samples: " + samples);
        top("self", self, 40, samples);
        top("total", total, 120, samples);
        top("callers", callers, 50, samples);
        top("allocated-type KB", allocated, 20, 1024);
        top("allocated-at KB", allocatedBy, 30, 1024);
    }

    private static String name(RecordedFrame frame) {
        String type = frame.getMethod().getType().getName().replaceFirst("\\$\\$Lambda.*", "\\$lambda");
        return type + "." + frame.getMethod().getName();
    }

    private static void top(String title, Map<String, Long> values, int limit, long divisor) {
        values.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(limit)
                .forEach(entry -> System.out.println("PROFILE " + title + " "
                        + (title.startsWith("allocated")
                                ? Long.toString(entry.getValue() / divisor)
                                : String.format("%.1f%%", 100.0 * entry.getValue() / Math.max(1, divisor)))
                        + " " + entry.getKey()));
    }
}
