package dev.itsdropper.vantaboost.vulkan.integration;

import dev.itsdropper.vantaboost.vulkan.mc.VantaBoostSettings;
import name.vantaclient.api.ModDescriptor;
import name.vantaclient.api.VantaClientIntegration;
import name.vantaclient.api.setting.SettingDefinition;

/** Optional settings bridge. Vanta Client is not required to run VantaBoost. */
public final class VantaBoostIntegration implements VantaClientIntegration {
    @Override
    public ModDescriptor createDescriptor() {
        return ModDescriptor.builder("vantaboost_vulkan", "VantaBoost")
                .description("Vulkan renderer performance controls")
                .version("0.1.0")
                .setting(SettingDefinition.bool(
                        "gpu_mesh_path",
                        "GPU-driven terrain",
                        "Use task and mesh shaders for Sodium terrain when supported. Disable to use indexed rendering.",
                        true,
                        VantaBoostSettings::gpuMeshPath,
                        VantaBoostSettings::setGpuMeshPath))
                .build();
    }
}
