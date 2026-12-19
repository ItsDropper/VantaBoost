package dev.itsdropper.vantaboost.vulkan.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_API_VERSION_1_0;
import static org.lwjgl.vulkan.VK12.VK_API_VERSION_1_2;
import static org.lwjgl.vulkan.VK13.VK_API_VERSION_1_3;

class VulkanApiCompatibilityTest {
    @Test
    void refusesLoadersBelowTheRendererBaseline() {
        assertEquals(0, VulkanApiCompatibility.negotiateInstanceApiVersion(VK_API_VERSION_1_0));
        assertEquals(0, VulkanApiCompatibility.negotiateInstanceApiVersion(VK_API_VERSION_1_2 - 1));
    }

    @Test
    void negotiatesTheHighestSupportedVersionUpToOneThree() {
        assertEquals(VK_API_VERSION_1_2,
                VulkanApiCompatibility.negotiateInstanceApiVersion(VK_API_VERSION_1_2));
        assertEquals(VK_API_VERSION_1_3,
                VulkanApiCompatibility.negotiateInstanceApiVersion(VK_API_VERSION_1_3));
        assertEquals(VK_API_VERSION_1_3,
                VulkanApiCompatibility.negotiateInstanceApiVersion(VK_API_VERSION_1_3 + 0x1000));
    }

    @Test
    void retriesOnlyIncompatibleDriverAtTheVulkanOneTwoBaseline() {
        assertEquals(VK_API_VERSION_1_2,
                VulkanApiCompatibility.lowerInstanceApiVersionAfterIncompatibleDriver(
                        VK_API_VERSION_1_3, -9));
        assertEquals(0,
                VulkanApiCompatibility.lowerInstanceApiVersionAfterIncompatibleDriver(
                        VK_API_VERSION_1_3, -3));
        assertEquals(0,
                VulkanApiCompatibility.lowerInstanceApiVersionAfterIncompatibleDriver(
                        VK_API_VERSION_1_2, -9));
    }

    @Test
    void deviceApiIsBoundedByBothInstanceAndPhysicalDeviceVersions() {
        assertEquals(VK_API_VERSION_1_2,
                VulkanApiCompatibility.effectiveDeviceApiVersion(VK_API_VERSION_1_3, VK_API_VERSION_1_2));
        assertEquals(VK_API_VERSION_1_2,
                VulkanApiCompatibility.effectiveDeviceApiVersion(VK_API_VERSION_1_2, VK_API_VERSION_1_3));
        assertEquals(0, VulkanApiCompatibility.effectiveDeviceApiVersion(0, VK_API_VERSION_1_3));
    }

    @Test
    void selectsExtensionAliasesOnlyForTheVulkanOneTwoCompatibilityPath() {
        assertTrue(VulkanApiCompatibility.requiresKhr13Extensions(VK_API_VERSION_1_2));
        assertFalse(VulkanApiCompatibility.requiresKhr13Extensions(VK_API_VERSION_1_3));
    }

    @Test
    void formatsVersionsAndVkResultsForDiagnostics() {
        assertEquals("1.2.0", VulkanApiCompatibility.formatVersion(VK_API_VERSION_1_2));
        assertEquals("unavailable", VulkanApiCompatibility.formatVersion(0));
        assertEquals("VK_ERROR_INCOMPATIBLE_DRIVER", VulkanApiCompatibility.describeVkResult(-9));
        assertEquals("VkResult 12345", VulkanApiCompatibility.describeVkResult(12345));
    }
}
