package dev.itsdropper.vantaboost.vulkan;

import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.GpuDevice;
import dev.itsdropper.vantaboost.vulkan.core.VkCore;
import dev.itsdropper.vantaboost.vulkan.mc.VkGpuDevice;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gl.GlBackend;
import net.minecraft.client.gl.ShaderSourceGetter;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL32C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/** Selects Vulkan before Minecraft creates its window; all redirected GL calls retain an OpenGL fallback. */
public final class VkBoot {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");
    private static Boolean active;
    private static VkGpuDevice device;
    private static boolean vsync;

    private VkBoot() {}

    public static boolean active() {
        if (active == null) {
            active = false;
            if (Boolean.getBoolean("vantaboost.vulkan")) {
                try {
                    if (!GLFWVulkan.glfwVulkanSupported()) {
                        LOGGER.warn("Vulkan requested but GLFW reports no Vulkan loader/device support; using OpenGL");
                    } else {
                        String reason = VkCore.probe();
                        if (reason != null) {
                            LOGGER.warn("Vulkan unavailable: {}. Using OpenGL.", reason);
                        } else {
                            active = true;
                            LOGGER.info("Vulkan 1.3 device probe passed");
                        }
                    }
                } catch (Throwable error) {
                    LOGGER.warn("Vulkan probe failed; using OpenGL", error);
                }
            }
        }
        return active;
    }

    public static VkGpuDevice device() {
        return device;
    }

    public static long createWindow(int width, int height, CharSequence title, long monitor, long share) {
        if (active()) {
            GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
        }
        return GLFW.glfwCreateWindow(width, height, title, monitor, share);
    }

    public static GpuDevice createDevice(long window, int debugVerbosity, boolean sync,
                                         ShaderSourceGetter shaderSources, boolean renderDebugLabels) {
        if (!active()) {
            return new GlBackend(window, debugVerbosity, sync, shaderSources, renderDebugLabels);
        }
        Path cache = FabricLoader.getInstance().getGameDir().resolve(".vantaboost").resolve("cache");
        try {
            device = new VkGpuDevice(window, shaderSources, vsync, cache);
            LOGGER.info("VantaBoost Vulkan renderer initialized: {}", device.getImplementationInformation());
            return device;
        } catch (Throwable error) {
            LOGGER.error("Vulkan device initialization failed after the no-API window was created. OpenGL fallback is no longer possible in this process.", error);
            throw new IllegalStateException("VantaBoost Vulkan initialization failed; remove -Dvantaboost.vulkan=true to launch with OpenGL", error);
        }
    }

    public static void swapBuffers(long window) {
        if (device == null) GLFW.glfwSwapBuffers(window);
        else device.endFrame();
    }

    public static void swapInterval(int interval) {
        if (active != null && active) {
            vsync = interval != 0;
            if (device != null) device.setVsync(vsync);
        } else {
            GLFW.glfwSwapInterval(interval);
        }
    }

    public static void bindFramebuffer(int target, int framebuffer) {
        if (device == null) GlStateManager._glBindFramebuffer(target, framebuffer);
    }

    public static void glEnable(int cap) { if (device == null) GL11.glEnable(cap); }
    public static void glDisable(int cap) { if (device == null) GL11.glDisable(cap); }
    public static void glScissor(int x, int y, int width, int height) {
        if (device == null) GL11.glScissor(x, y, width, height);
    }
    public static long glFenceSync(int condition, int flags) {
        return device == null ? GL32C.glFenceSync(condition, flags) : 1L;
    }
    public static int glClientWaitSync(long sync, int flags, long timeout) {
        return device == null ? GL32C.glClientWaitSync(sync, flags, timeout) : GL32C.GL_ALREADY_SIGNALED;
    }
    public static void glDeleteSync(long sync) { if (device == null) GL32C.glDeleteSync(sync); }

    public static void closed() {
        device = null;
    }
}