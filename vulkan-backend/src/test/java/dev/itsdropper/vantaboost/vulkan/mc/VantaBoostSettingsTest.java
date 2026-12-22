package dev.itsdropper.vantaboost.vulkan.mc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Properties;

import org.junit.jupiter.api.Test;

class VantaBoostSettingsTest {
    @Test
    void keepsGpuMeshPathDisabledByDefault() {
        assertFalse(VantaBoostSettings.readGpuMeshPath(new Properties()));
    }

    @Test
    void respectsExplicitlyDisabledGpuMeshPath() {
        Properties properties = new Properties();
        properties.setProperty("gpuMeshPathQuadExpansion", "false");

        assertFalse(VantaBoostSettings.readGpuMeshPath(properties));
    }

    @Test
    void respectsExplicitlyEnabledGpuMeshPath() {
        Properties properties = new Properties();
        properties.setProperty("gpuMeshPathQuadExpansion", "true");

        assertTrue(VantaBoostSettings.readGpuMeshPath(properties));
    }
}
