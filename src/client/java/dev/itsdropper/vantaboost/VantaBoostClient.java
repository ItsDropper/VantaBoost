package dev.itsdropper.vantaboost;

import net.fabricmc.api.ClientModInitializer;
import java.lang.reflect.Method;

/** Client entrypoint. Vulkan implementation classes are isolated in the nested backend mod. */
public final class VantaBoostClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        if (!Boolean.getBoolean("vantaboost.vulkan.preflight")) {
            return;
        }

        try {
            Class<?> preflight = Class.forName(
                    "dev.itsdropper.vantaboost.vulkan.VulkanBackendPreflight", true,
                    Thread.currentThread().getContextClassLoader()
            );
            preflight.getMethod("installIntoInstanceFolder").invoke(null);
            Object result = preflight.getMethod("probe").invoke(null);
            Class<?> type = result.getClass();
            boolean supported = (boolean) type.getMethod("supported").invoke(result);
            if (supported) {
                VantaBoost.LOGGER.info("Vulkan preflight passed: {} (Vulkan {}). This is capability detection only; OpenGL remains active.",
                        type.getMethod("deviceName").invoke(result),
                        type.getMethod("apiVersionString").invoke(result));
            } else {
                VantaBoost.LOGGER.warn("Vulkan preflight rejected the current system: {}",
                        type.getMethod("reason").invoke(result));
            }
        } catch (ReflectiveOperationException | LinkageError error) {
            VantaBoost.LOGGER.warn("Vulkan preflight could not be loaded from the backend module", error);
        }
    }
}
