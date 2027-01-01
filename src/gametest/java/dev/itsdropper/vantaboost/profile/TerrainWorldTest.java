package dev.itsdropper.vantaboost.profile;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import javax.imageio.ImageIO;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Screenshot;

/**
 * Draws real terrain with the Vulkan backend next to Sodium: solid, cutout and translucent blocks, sections that are
 * still fading in, and rebuilds after edits. Screenshots are printed to the log as base64 so they can be looked at.
 */
@SuppressWarnings("UnstableApiUsage")
public final class TerrainWorldTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        boolean meshPath = Boolean.getBoolean("vantaboost.test.meshPath");
        context.runOnClient(client -> setMeshPath(meshPath));
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            world.getClientLevel().waitForChunksRender();
            TestServerContext server = world.getServer();
            server.runCommand("time set noon");
            server.runCommand("gamemode spectator @p");
            server.runCommand("execute as @p at @s run tp @s ~ ~6 ~ 0 25");
            server.runCommand("execute as @p at @s run fill ~-8 ~-5 ~10 ~-3 ~-1 ~10 glass");
            server.runCommand("execute as @p at @s run fill ~-2 ~-5 ~10 ~2 ~-1 ~10 oak_leaves[persistent=true]");
            server.runCommand("execute as @p at @s run fill ~3 ~-5 ~10 ~8 ~-1 ~10 red_stained_glass");
            server.runCommand("execute as @p at @s run fill ~-6 ~-5 ~14 ~6 ~-3 ~14 bricks");
            context.waitTicks(60);
            context.runOnClient(client -> client.options.hideGui = true);
            context.waitTicks(5);
            look(context, "blocks");
            // Far away and back: new regions, new region ids, sections fading in.
            server.runCommand("execute as @p at @s run tp @s ~200 ~ ~200");
            context.waitTicks(10);
            world.getClientLevel().waitForChunksRender();
            look(context, "moved");
            server.runCommand("execute as @p at @s run tp @s ~-200 ~ ~-200");
            context.waitTicks(10);
            world.getClientLevel().waitForChunksRender();
            context.waitTicks(40);
            look(context, "returned");
            context.runOnClient(client -> {
                System.out.println("TERRAIN backend "
                        + com.mojang.blaze3d.systems.RenderSystem.getDevice().getBackendName());
                client.options.hideGui = false;
            });
        }
    }

    private static void setMeshPath(boolean enabled) {
        try {
            Class.forName("dev.itsdropper.vantaboost.vulkan.mc.VantaBoostSettings")
                    .getMethod("setGpuMeshPath", boolean.class).invoke(null, enabled);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("The Vulkan backend is not loaded", error);
        }
    }

    /**
     * Reads back the last frame the game loop drew. The gametest's own takeScreenshot renders an extra frame without
     * the level update step, where Sodium 0.9 prepares its terrain uniforms, so it throws with or without this mod.
     */
    private static void look(ClientGameTestContext context, String name) {
        AtomicReference<BufferedImage> frame = new AtomicReference<>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.getMainRenderTarget(), image -> {
            try (image) {
                BufferedImage copy = new BufferedImage(427, 240, BufferedImage.TYPE_INT_RGB);
                for (int y = 0; y < 240; y++) {
                    for (int x = 0; x < 427; x++) {
                        copy.setRGB(x, y, image.getPixel(x * image.getWidth() / 427, y * image.getHeight() / 240));
                    }
                }
                frame.set(copy);
            }
        }));
        context.waitFor(client -> frame.get() != null);
        try {
            BufferedImage small = frame.get();
            Set<Integer> colours = new HashSet<>();
            for (int y = 120; y < 240; y++) {
                for (int x = 0; x < 427; x++) colours.add(small.getRGB(x, y) & 0xF0F0F0);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ImageIO.write(small, "png", bytes);
            String text = Base64.getEncoder().encodeToString(bytes.toByteArray());
            for (int i = 0; i < text.length(); i += 4000) {
                System.out.println("TERRAIN png " + name + " " + text.substring(i, Math.min(text.length(), i + 4000)));
            }
            // The lower half is ground and walls; a few colours means nothing but sky was drawn.
            if (colours.size() < 12) throw new IllegalStateException("No terrain in " + name + ": " + colours.size() + " colours");
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }
}
