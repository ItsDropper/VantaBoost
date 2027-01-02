package dev.itsdropper.vantaboost.vulkan;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import dev.itsdropper.vantaboost.vulkan.compat.DistantHorizonsLightmapBridge;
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

        // DH may bind MinecraftRenderWrapper after the first lightmap update.
        // Retry on the client thread so the first early update is not fatal and
        // the latest texture is forwarded after DH finishes client setup.
        if (FabricLoader.getInstance().isModLoaded("distanthorizons")) {
            ClientTickEvents.END_CLIENT_TICK.register(client -> DistantHorizonsLightmapBridge.sync());
            LOGGER.info("Registered deferred Distant Horizons lightmap synchronization.");
        }

        if (!Boolean.getBoolean("vantaboost.vulkan.preflight")) return;
        VulkanBackendPreflight.Result result = VulkanBackendPreflight.probe();
        if (result.supported()) {
            LOGGER.info("Vulkan preflight passed: {}. OpenGL remains active.", result.reason());
        } else {
            LOGGER.warn("Vulkan preflight rejected this system: {}", result.reason());
        }
    }
}
