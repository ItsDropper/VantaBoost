package dev.itsdropper.vantaboost.vulkan.mixin;

/**
 * Renderer compatibility policy for the optional Vulkan backend.
 *
 * Iris owns an OpenGL shader-pack pipeline. The Vulkan backend currently
 * replaces Minecraft's GL calls and cannot preserve that pipeline, so it
 * must remain completely inactive when Iris is present.
 */
final class VulkanCompatibility {
    private VulkanCompatibility() {
    }

    static boolean isBackendAllowed(boolean irisLoaded) {
        return !irisLoaded;
    }
}
