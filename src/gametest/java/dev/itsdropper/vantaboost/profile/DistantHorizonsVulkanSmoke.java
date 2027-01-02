package dev.itsdropper.vantaboost.profile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;

/** Loads a real client world with DH 3.5.0 active on VantaBoost's Vulkan device. */
@SuppressWarnings("UnstableApiUsage")
public final class DistantHorizonsVulkanSmoke implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (!FabricLoader.getInstance().isModLoaded("distanthorizons")) {
            throw new IllegalStateException("Distant Horizons is not loaded in the Vulkan integration smoke test");
        }
        verifyRenderingApi();
        System.out.println("PROFILE DH smoke: creating test world");

        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            System.out.println("PROFILE DH smoke: test world created");
            populate(world.getServer());
            System.out.println("PROFILE DH smoke: world populated");

            // Do not wait for every chunk renderer to become idle: Distant Horizons
            // owns asynchronous LOD work and can keep that condition open indefinitely.
            // A bounded tick window exercises the normal world render loop instead.
            context.waitTicks(40);
            System.out.println("PROFILE DH smoke: 40 render ticks completed");
            context.waitTicks(80);
            System.out.println("PROFILE DH smoke: 120 render ticks completed");

            context.runOnClient(client -> {
                String backend = RenderSystem.getDevice().getBackendName();
                System.out.println("PROFILE graphics backend " + backend);
                if (!"Vulkan".equalsIgnoreCase(backend)) {
                    throw new IllegalStateException("Expected VantaBoost Vulkan, got " + backend);
                }
                if (!Boolean.getBoolean("vantaboost.dh.lightmap.bridge")) {
                    throw new IllegalStateException("Distant Horizons never received the backend-neutral Minecraft GpuTexture");
                }
                System.out.println("PROFILE DH lightmap bridge active");
                reportDistantHorizonsPipelines();
            });
            System.out.println("PROFILE DH smoke: taking screenshot");
            context.takeScreenshot("distant-horizons-vulkan-smoke");
            System.out.println("PROFILE DH smoke: completed");
        }
    }

    private static void verifyRenderingApi() {
        Path config = FabricLoader.getInstance().getConfigDir().resolve("DistantHorizons.toml");
        try {
            List<String> lines = Files.readAllLines(config);
            boolean inExperimental = false;
            boolean found = false;
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                    inExperimental = trimmed.equals("[client.advanced.graphics.experimental]");
                } else if (inExperimental && trimmed.matches("renderingApi\\s*=\\s*\"BLAZE_3D\"(?:\\s*#.*)?")) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                throw new IllegalStateException("Distant Horizons renderingApi was not changed to BLAZE_3D");
            }
            System.out.println("PROFILE DH rendering API BLAZE_3D");
        } catch (IOException error) {
            throw new IllegalStateException("Could not read the Distant Horizons config used by the smoke test", error);
        }
    }

    /**
     * Reports whether DH submitted Blaze3D pipelines to VantaBoost's GPU device.
     * This is diagnostic rather than an assertion until the 3.5.0 runtime path is
     * known to use a stable pipeline resource namespace.
     */
    private static void reportDistantHorizonsPipelines() {
        try {
            Class<?> deviceType = Class.forName("dev.itsdropper.vantaboost.vulkan.mc.VkGpuDevice");
            Object device = RenderSystem.getDevice();
            if (!deviceType.isInstance(device)) {
                throw new IllegalStateException("VantaBoost Vulkan device class is not active");
            }

            var devicePipelines = deviceType.getDeclaredField("pipelines");
            devicePipelines.setAccessible(true);
            Object pipelines = devicePipelines.get(device);
            var pipelineMapField = pipelines.getClass().getDeclaredField("pipelines");
            pipelineMapField.setAccessible(true);
            Object values = pipelineMapField.get(pipelines);
            if (!(values instanceof java.util.Map<?, ?> pipelineMap)) {
                throw new IllegalStateException("Vulkan pipeline cache is not a map");
            }

            java.util.List<String> distantHorizons = new java.util.ArrayList<>();
            for (Object pipeline : pipelineMap.keySet()) {
                Object location = pipeline.getClass().getMethod("getLocation").invoke(pipeline);
                String resourceId = String.valueOf(location);
                if (resourceId.toLowerCase(java.util.Locale.ROOT).contains("distanthorizons")) {
                    distantHorizons.add(resourceId);
                }
            }
            System.out.println("PROFILE DH Vulkan pipeline IDs: "
                    + (distantHorizons.isEmpty() ? "NONE" : String.join(", ", distantHorizons)));
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Could not inspect the Vulkan pipeline cache for DH render pipelines", error);
        }
    }

    private static void populate(TestServerContext server) {
        server.runCommand("gamerule doDaylightCycle false");
        server.runCommand("gamerule doMobSpawning false");
        server.runCommand("execute as @p at @s run tp @s ~ ~4 ~ 0 15");
    }
}
