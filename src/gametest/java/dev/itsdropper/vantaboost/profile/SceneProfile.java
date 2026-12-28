package dev.itsdropper.vantaboost.profile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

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
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            world.getClientWorld().waitForChunksRender();
            populate(world.getServer());
            context.waitTicks(200);
            context.takeScreenshot("profile-scene");
            context.runOnClient(client -> System.out.println("PROFILE entities in client world: "
                    + client.level.getEntityCount()));
            record(context);
        }
    }

    private static void populate(TestServerContext server) {
        server.runCommand("time set noon");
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
