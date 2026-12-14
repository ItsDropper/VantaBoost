package dev.itsdropper.vantaboost.vulkan;

import net.fabricmc.api.ClientModInitializer;
import dev.itsdropper.vantaboost.vulkan.mc.VantaBoostSettings;
import org.lwjgl.system.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Initializes backend-local setup after Fabric has loaded the nested backend mod. */
public final class VulkanBackendClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");

    static {
        // VkInstance eagerly enumerates every device extension on MemoryStack.
        // NVIDIA's extension list can exceed LWJGL's 64 KiB default.
        Configuration.STACK_SIZE.set(Math.max(Configuration.STACK_SIZE.get(64), 256));
    }

    @Override
    public void onInitializeClient() {
        LOGGER.info("LWJGL MemoryStack configured for {} KiB",
                Configuration.STACK_SIZE.get(64));
        VantaBoostSettings.load();
        try {
            VulkanBackendPreflight.installIntoInstanceFolder();
        } catch (RuntimeException error) {
            LOGGER.error("Failed to copy the Vulkan backend into the instance .vantaboost folder", error);
        }

        if (!Boolean.getBoolean("vantaboost.vulkan.preflight")) return;
        VulkanBackendPreflight.Result result = VulkanBackendPreflight.probe();
        if (result.supported()) {
            LOGGER.info("Vulkan preflight passed: {} (Vulkan {}). OpenGL remains active.",
                    result.deviceName(), result.apiVersionString());
        } else {
            LOGGER.warn("Vulkan preflight rejected this system: {}", result.reason());
        }
    }
}
