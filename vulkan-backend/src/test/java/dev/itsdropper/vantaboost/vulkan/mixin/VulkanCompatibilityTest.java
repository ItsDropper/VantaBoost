package dev.itsdropper.vantaboost.vulkan.mixin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanCompatibilityTest {
    @Test
    void keepsVulkanRedirectsDisabledWhenIrisIsInstalled() {
        assertFalse(VulkanCompatibility.isBackendAllowed(true, false, "mc1.21.11-0.8.12"));
    }

    @Test
    void keepsVulkanDisabledWhenSodiumIsMissing() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, false, null));
    }

    @Test
    void keepsVulkanDisabledForUnknownSodiumVersions() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, false, "mc1.21.11-0.8.11"));
        assertFalse(VulkanCompatibility.isBackendAllowed(false, false, "mc1.21.11-0.8.16"));
        assertFalse(VulkanCompatibility.isBackendAllowed(false, false, "mc1.21.11-0.8.120"));
    }

    @Test
    void allowsOnlyTestedSodiumVersions() {
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, "mc1.21.11-0.8.12"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, "0.8.12"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, "0.8.12+mc1.21.11"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, "0.8.13+mc1.21.11"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, "mc1.21.11-0.8.14"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, false, "0.8.15+mc1.21.11"));
    }

    @Test
    void keepsVulkanDisabledWhenDistantHorizonsIsInstalled() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, true, "mc1.21.11-0.8.15"));
        assertFalse(VulkanCompatibility.isBackendAllowed(false, true, null));
    }

    @Test
    void testOnlySodiumOverrideCannotBypassDistantHorizonsCompatibility() {
        String previous = System.getProperty("vantaboost.vulkan.anySodium");
        try {
            System.setProperty("vantaboost.vulkan.anySodium", "true");
            assertFalse(VulkanCompatibility.isBackendAllowed(false, true, "mc1.21.11-0.8.15"));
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
        assertFalse(VulkanCompatibility.isBackendAllowed(false, false, "mc1.21.11-0.8.12-beta.1"));
    }
}
