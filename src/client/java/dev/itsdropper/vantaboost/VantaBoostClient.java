package dev.itsdropper.vantaboost;

import net.fabricmc.api.ClientModInitializer;

/** Client entrypoint reserved for VantaBoost-owned client initialization. */
public final class VantaBoostClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        // Vulkan initialization belongs to the isolated vantaboost_vulkan nested mod.
    }
}
