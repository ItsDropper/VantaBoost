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

        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            populate(world.getServer());
            world.getClientWorld().waitForChunksRender();
            context.waitTicks(200);
            context.runOnClient(client -> {
                String backend = RenderSystem.getDevice().getBackendName();
                System.out.println("PROFILE graphics backend " + backend);
                if (!"Vulkan".equalsIgnoreCase(backend)) {
                    throw new IllegalStateException("Expected VantaBoost Vulkan, got " + backend);
                }
            });
            context.takeScreenshot("distant-horizons-vulkan-smoke");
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

    private static void populate(TestServerContext server) {
        server.runCommand("gamerule doDaylightCycle false");
        server.runCommand("gamerule doMobSpawning false");
        server.runCommand("execute as @p at @s run fill ~-32 ~-1 ~-32 ~32 ~-1 ~32 minecraft:stone");
        server.runCommand("execute as @p at @s run fill ~-24 ~ ~-24 ~24 ~7 ~24 minecraft:air");
        server.runCommand("execute as @p at @s run tp @s ~ ~4 ~ 0 15");
    }
}
