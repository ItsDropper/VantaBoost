package dev.itsdropper.vantaboost;

import net.fabricmc.api.ClientModInitializer;
import org.lwjgl.system.Configuration;

/** Client entrypoint reserved for VantaBoost-owned client initialization. */
public final class VantaBoostClient implements ClientModInitializer {
    static {
        // LWJGL's VkInstance constructor eagerly enumerates every device extension.
        // On NVIDIA this can exceed the 64 KiB default MemoryStack capacity.
        // Configure the larger stack before the first Vulkan probe initializes it.
        Configuration.STACK_SIZE.set(Math.max(Configuration.STACK_SIZE.get(64), 256));
    }

    @Override
    public void onInitializeClient() {
        // Vulkan initialization belongs to the isolated vantaboost_vulkan nested mod.
    }
}
