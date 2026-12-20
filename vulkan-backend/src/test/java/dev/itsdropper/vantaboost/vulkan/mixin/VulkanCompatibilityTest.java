package dev.itsdropper.vantaboost.vulkan.mixin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanCompatibilityTest {
    @Test
    void keepsOpenGlWhenIrisIsInstalled() {
        assertFalse(VulkanCompatibility.isBackendAllowed(true, null));
    }

    @Test
    void keepsOpenGlWhenSodiumIsInstalledWithoutAnAdapter() {
        assertFalse(VulkanCompatibility.isBackendAllowed(false, "0.9.0"));
    }

    @Test
    void allowsVulkanWithoutRendererMods() {
        assertTrue(VulkanCompatibility.isBackendAllowed(false, null));
    }
}
