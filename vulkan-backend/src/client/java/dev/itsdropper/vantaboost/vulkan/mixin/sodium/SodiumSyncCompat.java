package dev.itsdropper.vantaboost.vulkan.mixin.sodium;

import dev.itsdropper.vantaboost.vulkan.VkBoot;
import org.lwjgl.opengl.GL32C;

/**
 * Runtime bridge for Sodium's frame fences.
 *
 * <p>When Vulkan is active, Sodium's GL sync objects are represented by a
 * bounded sentinel queue. VkStream's timeline semaphore owns the actual
 * command-buffer and upload-ring lifetime. When Vulkan is not active, every
 * operation delegates to the original OpenGL implementation.
 */
public final class SodiumSyncCompat {
    private static final long VULKAN_FENCE_SENTINEL = 1L;

    private SodiumSyncCompat() {
    }

    public static long glFenceSync(long condition, int flags) {
        if (VkBoot.device() != null) {
            return VULKAN_FENCE_SENTINEL;
        }
        return GL32C.glFenceSync(condition, flags);
    }

    public static int glClientWaitSync(long sync, int flags, long timeout) {
        if (VkBoot.device() != null) {
            return GL32C.GL_ALREADY_SIGNALED;
        }
        return GL32C.glClientWaitSync(sync, flags, timeout);
    }

    public static void glDeleteSync(long sync) {
        if (VkBoot.device() == null) {
            GL32C.glDeleteSync(sync);
        }
    }
}
