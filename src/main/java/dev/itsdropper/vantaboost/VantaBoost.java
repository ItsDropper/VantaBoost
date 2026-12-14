package dev.itsdropper.vantaboost;

import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Common entrypoint. Keep initialization independent from client integrations. */
public final class VantaBoost implements ModInitializer {
    public static final String MOD_ID = "vantaboost";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    static {
        // Set the LWJGL property before its Configuration/MemoryStack classes are loaded.
        // This common entrypoint has no LWJGL linkage, so it remains safe on dedicated servers.
        String configured = System.getProperty("org.lwjgl.system.stackSize");
        try {
            if (configured == null || Integer.parseInt(configured) < 256) {
                System.setProperty("org.lwjgl.system.stackSize", "256");
            }
        } catch (NumberFormatException ignored) {
            System.setProperty("org.lwjgl.system.stackSize", "256");
        }
    }

    @Override
    public void onInitialize() {
        LOGGER.info("VantaBoost initialized");
    }
}
