package dev.itsdropper.vantaboost;

import net.fabricmc.api.ClientModInitializer;

/** Client entrypoint reserved for VantaBoost-owned client initialization. */
public final class VantaBoostClient implements ClientModInitializer {
    static {
        // Set this before LWJGL Configuration/MemoryStack are first initialized.
        // The Vulkan backend also applies the setting through Configuration directly.
        System.setProperty("org.lwjgl.system.stackSize", "256");
    }

    @Override
    public void onInitializeClient() {
        // Vulkan initialization belongs to the isolated vantaboost_vulkan nested mod.
    }
}
