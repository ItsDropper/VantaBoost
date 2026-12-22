package dev.itsdropper.vantaboost.vulkan;

import dev.itsdropper.vantaboost.vulkan.core.VkCore;
import dev.itsdropper.vantaboost.vulkan.mc.VkGpuDevice;
import net.fabricmc.loader.api.FabricLoader;
import com.mojang.blaze3d.shaders.ShaderSource;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.opengl.WGL;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/** Selects Vulkan before Minecraft creates its window; all redirected GL calls retain an OpenGL fallback. */
public final class VkBoot {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");
    private static Boolean active;
    private static VkGpuDevice device;
    private static boolean vsync;
    private static final long VULKAN_WGL_CONTEXT_SENTINEL = Long.MIN_VALUE;

    private VkBoot() {}

    public static boolean active() {
        if (active == null) {
            active = false;
            try {
                if (!GLFWVulkan.glfwVulkanSupported()) {
                    LOGGER.info("Vulkan unavailable: GLFW reports no Vulkan loader/device support. Using OpenGL.");
                } else {
                    String reason = VkCore.probe();
                    if (reason != null) {
                        LOGGER.info("Vulkan unavailable: {}. Using OpenGL.", reason);
                    } else {
                        active = true;
                        LOGGER.info("Vulkan compatibility probe passed; selecting the negotiated Vulkan backend for this launch.");
                    }
                }
            } catch (Throwable error) {
                LOGGER.warn("Vulkan probe failed; using OpenGL", error);
            }
        }
        return active;
    }

    public static VkGpuDevice device() {
        return device;
    }

    public static VkGpuDevice createDevice(long window, ShaderSource shaderSources) {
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

    /**
     * Sodium polls WGL from its OpenGL context-replacement check after every
     * presented frame. A Vulkan-only window has no WGL context; returning NULL
     * forever makes Sodium repeat its post-launch checks every frame. Use a
     * stable sentinel for Vulkan so Sodium performs that check only once.
     */
    public static long wglGetCurrentContext(MemoryStack stack) {
        return device != null ? VULKAN_WGL_CONTEXT_SENTINEL : WGL.wglGetCurrentContext(stack);
    }

    /** Minecraft may set VSync before or after the Vulkan device is created. */
    public static void setVsync(boolean enabled) {
        vsync = enabled;
    }

    public static void closed() {
        device = null;
    }
}