package dev.itsdropper.vantaboost;

import dev.itsdropper.vantaboost.vulkan.VulkanBackendPreflight;
import net.fabricmc.api.ClientModInitializer;

/** Client-only entrypoint for renderer integrations and opt-in diagnostics. */
public final class VantaBoostClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        if (!Boolean.getBoolean("vantaboost.vulkan.preflight")) {
            return;
        }

        VulkanBackendPreflight.Result result = VulkanBackendPreflight.probe();
        if (result.supported()) {
            VantaBoost.LOGGER.info(
                    "Vulkan preflight passed: {} (Vulkan {}). This is capability detection only; OpenGL remains active.",
                    result.deviceName(),
                    result.apiVersionString()
            );
        } else {
            VantaBoost.LOGGER.warn("Vulkan preflight rejected the current system: {}", result.reason());
        }
    }
}
