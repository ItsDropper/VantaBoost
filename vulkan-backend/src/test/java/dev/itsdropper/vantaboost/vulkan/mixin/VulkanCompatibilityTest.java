package dev.itsdropper.vantaboost.vulkan.mixin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanCompatibilityTest {
    @Test
    void keepsVulkanRedirectsDisabledWhenIrisIsInstalled() {
        assertFalse(VulkanCompatibility.isBackendAllowed(true, "mc1.21.11-0.8.12"));
    }

    @Test
    void keepsVulkanDisabledWhenSodiumIsMissing() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, null));
    }

    @Test
    void keepsVulkanDisabledForUnknownSodiumVersions() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, "mc1.21.11-0.8.11"));
        assertFalse(VulkanCompatibility.isBackendAllowed(false, "mc1.21.11-0.8.16"));
        assertFalse(VulkanCompatibility.isBackendAllowed(false, "mc1.21.11-0.8.120"));
    }

    @Test
    void allowsOnlyTestedSodiumVersions() {
        assertTrue(VulkanCompatibility.isBackendAllowed(false, "mc1.21.11-0.8.12"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, "0.8.12"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, "0.8.12+mc1.21.11"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, "0.8.13+mc1.21.11"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, "mc1.21.11-0.8.14"));
        assertTrue(VulkanCompatibility.isBackendAllowed(false, "0.8.15+mc1.21.11"));
    }

    @Test
    void rejectsPrereleaseVersionsUntilTheirAbiIsValidated() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, "mc1.21.11-0.8.12-beta.1"));
    }
}
