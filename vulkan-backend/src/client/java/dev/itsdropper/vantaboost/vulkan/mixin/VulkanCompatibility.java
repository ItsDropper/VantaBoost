package dev.itsdropper.vantaboost.vulkan.mixin;

/**
 * Fail-closed renderer compatibility policy for the optional Vulkan backend.
 *
 * Without a Sodium terrain adapter for this Minecraft version, the backend runs only
 * when neither Iris nor Sodium is installed. Unknown renderer mods must stay on OpenGL
 * rather than entering a partially compatible Vulkan path.
 */
final class VulkanCompatibility {
    private VulkanCompatibility() {
    }

    static boolean isBackendAllowed(boolean irisLoaded, String sodiumVersion) {
        return !irisLoaded && sodiumVersion == null;
    }
}
