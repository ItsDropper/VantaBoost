package dev.itsdropper.vantaboost.vulkan.mixin;

/**
 * Fail-closed renderer compatibility policy for the optional Vulkan backend.
 *
 * The Sodium bridge is compiled against Sodium 0.9.4 for Minecraft 26.1.2.
 * Unknown renderer versions must stay on OpenGL rather than entering a
 * partially compatible Vulkan path.
 */
final class VulkanCompatibility {
    /** Releases with the same renderer interface; CI renders a world with each. */
    static final java.util.Set<String> SUPPORTED_SODIUM_VERSIONS = java.util.Set.of("0.9.2", "0.9.4");

    private VulkanCompatibility() {
    }

    static boolean isBackendAllowed(boolean irisLoaded, String sodiumVersion) {
        // anySodium is for the compatibility CI run only: it tries a Sodium release before it is allowed.
        return !irisLoaded && (sodiumVersion == null || isSupportedSodiumVersion(sodiumVersion)
                || Boolean.getBoolean("vantaboost.vulkan.anySodium"));
    }

    static boolean isSupportedSodiumVersion(String sodiumVersion) {
        // Fabric exposes the game suffix as build metadata: 0.9.4+mc26.1.2.
        String release = sodiumVersion.replace("mc26.1.2-", "").replace("+mc26.1.2", "");
        return SUPPORTED_SODIUM_VERSIONS.contains(release);
    }
}
