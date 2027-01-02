package dev.itsdropper.vantaboost.vulkan.mixin;

import java.util.Set;

/**
 * Fail-closed renderer compatibility policy for the optional Vulkan backend.
 *
 * The Sodium bridge is compiled against Sodium 0.8.12 for Minecraft 1.21.11.
 * Later releases are listed only after the shipped build has loaded a world on
 * Vulkan with them (sodium-compat.yml). Anything else stays on OpenGL.
 */
final class VulkanCompatibility {
    static final Set<String> SUPPORTED_SODIUM_VERSIONS = Set.of("0.8.12", "0.8.13", "0.8.14", "0.8.15");
    static final String SUPPORTED_DH_VERSION = "3.5.0";

    private VulkanCompatibility() {
    }

    static boolean isBackendAllowed(boolean irisLoaded, boolean distantHorizonsLoaded,
                                    boolean distantHorizonsVersionSupported,
                                    boolean distantHorizonsBlaze3dApiConfigured, String sodiumVersion) {
        // Iris requires DH's OpenGL integration. Without both a known DH build
        // and its Blaze3D API selection, DH can still reach its GlTexture cast
        // while VantaBoost supplies a backend-neutral Vulkan GpuTexture.
        if (irisLoaded || distantHorizonsLoaded
                && (!distantHorizonsVersionSupported || !distantHorizonsBlaze3dApiConfigured)) {
            return false;
        }
        return isSodiumVersionAllowed(sodiumVersion);
    }

    static boolean isSupportedDistantHorizonsVersion(String distantHorizonsVersion) {
        if (distantHorizonsVersion == null) return false;
        String normalized = distantHorizonsVersion.trim();
        return normalized.equals(SUPPORTED_DH_VERSION)
                || normalized.startsWith(SUPPORTED_DH_VERSION + "+")
                || normalized.equals(SUPPORTED_DH_VERSION + "-1.21.11")
                || normalized.startsWith(SUPPORTED_DH_VERSION + "-1.21.11+");
    }

    static boolean isSodiumVersionAllowed(String sodiumVersion) {
        return isSupportedSodiumVersion(sodiumVersion)
                || sodiumVersion != null && Boolean.getBoolean("vantaboost.vulkan.anySodium");
    }

    static boolean isSupportedSodiumVersion(String sodiumVersion) {
        if (sodiumVersion == null) return false;
        // Metadata carries the game version before or after: mc1.21.11-0.8.15, 0.8.15+mc1.21.11.
        String bare = sodiumVersion.replaceFirst("^mc1\\.21\\.11-", "").replaceFirst("\\+mc1\\.21\\.11$", "");
        return SUPPORTED_SODIUM_VERSIONS.contains(bare);
    }
}
