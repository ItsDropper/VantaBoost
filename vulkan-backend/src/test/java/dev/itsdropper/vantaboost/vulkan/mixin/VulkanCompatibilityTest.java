package dev.itsdropper.vantaboost.vulkan.mixin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanCompatibilityTest {
    @Test
    void keepsVulkanRedirectsDisabledWhenIrisIsInstalled() {
        assertFalse(VulkanCompatibility.isBackendAllowed(true, false, false, false, "mc1.21.11-0.8.12"));
        assertFalse(VulkanCompatibility.isBackendAllowed(true, true, true, true, "mc1.21.11-0.8.12"));
    }

    @Test
    void allowsOnlyTheExactDistantHorizonsVersionValidatedByTheRuntimeJob() {
        assertTrue(VulkanCompatibility.isSupportedDistantHorizonsVersion("3.5.0"));
        assertTrue(VulkanCompatibility.isSupportedDistantHorizonsVersion("3.5.0+mc1.21.11"));
        assertTrue(VulkanCompatibility.isSupportedDistantHorizonsVersion("3.5.0-1.21.11"));
        assertTrue(VulkanCompatibility.isSupportedDistantHorizonsVersion("3.5.0-1.21.11+fabric"));
        assertFalse(VulkanCompatibility.isSupportedDistantHorizonsVersion("3.5.0-beta.1"));
        assertFalse(VulkanCompatibility.isSupportedDistantHorizonsVersion("3.4.0"));
        assertFalse(VulkanCompatibility.isSupportedDistantHorizonsVersion("3.5.1"));
        assertFalse(VulkanCompatibility.isSupportedDistantHorizonsVersion("4.0.0"));
        assertFalse(VulkanCompatibility.isSupportedDistantHorizonsVersion(null));
    }

    @Test
    void keepsVulkanDisabledWhenSodiumIsMissing() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, false, false, false, null));
    }

    @Test
    void keepsVulkanDisabledForUnknownSodiumVersions() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, false, false, false, "mc1.21.11-0.8.11"));
        assertFalse(VulkanCompatibility.isBackendAllowed(false, false, false, false, "mc1.21.11-0.8.16"));
        assertFalse(VulkanCompatibility.isBackendAllowed(false, false, false, false, "mc1.21.11-0.8.120"));
    }

    @Test
    void allowsOnlyTestedSodiumVersionsWithoutDistantHorizons() {
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, false, false, "mc1.21.11-0.8.12"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, false, false, "0.8.12"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, false, false, "0.8.12+mc1.21.11"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, false, false, "0.8.13+mc1.21.11"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, false, false, "mc1.21.11-0.8.14"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, false, false, "0.8.15+mc1.21.11"));
    }

    @Test
    void allowsDistantHorizonsOnlyWhenVersionAndBlaze3dApiAreSupported() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, true, false, true, "mc1.21.11-0.8.15"));
        assertFalse(VulkanCompatibility.isBackendAllowed(false, true, true, false, "mc1.21.11-0.8.15"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, true, true, true, "mc1.21.11-0.8.15"));
    }

    @Test
    void sodiumTestOverrideDoesNotBypassDistantHorizonsCompatibility() {
        String previous = System.getProperty("vantaboost.vulkan.anySodium");
        try {
            System.setProperty("vantaboost.vulkan.anySodium", "true");
            assertFalse(VulkanCompatibility.isBackendAllowed(false, true, false, true, "mc1.21.11-0.8.15-beta.1"));
            assertFalse(VulkanCompatibility.isBackendAllowed(false, true, true, false, "mc1.21.11-0.8.15-beta.1"));
            assertTrue(VulkanCompatibility.isBackendAllowed(false, true, true, true, "mc1.21.11-0.8.15-beta.1"));
        } finally {
            if (previous == null) {
                System.clearProperty("vantaboost.vulkan.anySodium");
            } else {
                System.setProperty("vantaboost.vulkan.anySodium", previous);
            }
        }
    }

    @Test
    void rejectsPrereleaseVersionsUntilTheirAbiIsValidated() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, false, false, false, "mc1.21.11-0.8.12-beta.1"));
    }
}
