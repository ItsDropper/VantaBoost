package dev.itsdropper.vantaboost.vulkan.mixin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanCompatibilityTest {
    @Test
    void keepsVulkanRedirectsDisabledWhenIrisIsInstalled() {
        assertFalse(VulkanCompatibility.isBackendAllowed(true));
    }

    @Test
    void allowsVulkanRedirectsWhenIrisIsAbsent() {
        assertTrue(VulkanCompatibility.isBackendAllowed(false));
    }
}
