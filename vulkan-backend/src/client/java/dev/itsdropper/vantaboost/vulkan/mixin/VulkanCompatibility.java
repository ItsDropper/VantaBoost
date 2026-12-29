package dev.itsdropper.vantaboost.vulkan.mixin;

/**
 * Fail-closed renderer compatibility policy for the optional Vulkan backend.
 *
 * The current Sodium bridge is compiled and tested against Sodium 0.8.12
 * for Minecraft 1.21.11. Unknown renderer versions must stay on OpenGL
 * rather than entering a partially compatible Vulkan path.
 */
final class VulkanCompatibility {
    static final String SUPPORTED_SODIUM_VERSION = "mc1.21.11-0.8.12";

    private VulkanCompatibility() {
    }

    static boolean isBackendAllowed(boolean irisLoaded, String sodiumVersion) {
        // anySodium is for the compatibility CI run only: it tries a Sodium release before it is allowed.
        return !irisLoaded && (isSupportedSodiumVersion(sodiumVersion)
                || sodiumVersion != null && Boolean.getBoolean("vantaboost.vulkan.anySodium"));
    }

    static boolean isSupportedSodiumVersion(String sodiumVersion) {
        // Fabric metadata exposes the game suffix as a build qualifier:
        // 0.8.12+mc1.21.11. Accept only the exact stable ABI we compile against.
        return SUPPORTED_SODIUM_VERSION.equals(sodiumVersion)
                || "0.8.12".equals(sodiumVersion)
                || "0.8.12+mc1.21.11".equals(sodiumVersion);
    }
}
