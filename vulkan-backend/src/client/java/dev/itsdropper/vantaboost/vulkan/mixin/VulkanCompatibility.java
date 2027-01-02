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

    private VulkanCompatibility() {
    }

    static boolean isBackendAllowed(boolean irisLoaded, boolean distantHorizonsLoaded, String sodiumVersion) {
        // DH's 1.21.11 lightmap hook casts the active texture to GlTexture. The Vulkan
        // backend supplies a backend-neutral GpuTexture, so selecting Vulkan would crash
        // during world rendering. Keep DH on the known-compatible OpenGL path until a
        // renderer-neutral DH integration is implemented and validated.
        if (irisLoaded || distantHorizonsLoaded) return false;

        // anySodium is for the compatibility CI run only: it tries a Sodium release before it is allowed.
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
