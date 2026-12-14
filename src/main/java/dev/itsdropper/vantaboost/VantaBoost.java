package dev.itsdropper.vantaboost;

import net.fabricmc.api.ModInitializer;
import org.lwjgl.system.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Common entrypoint. Keep initialization independent from client integrations. */
public final class VantaBoost implements ModInitializer {
    public static final String MOD_ID = "vantaboost";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    static {
        // VkInstance capability discovery enumerates every device extension on LWJGL's
        // thread-local MemoryStack. NVIDIA drivers can expose enough extensions to exceed
        // LWJGL's 64 KiB default. Configure this before MemoryStack is initialized.
        Configuration.STACK_SIZE.set(Math.max(Configuration.STACK_SIZE.get(64), 256));
    }

    @Override
    public void onInitialize() {
        LOGGER.info("VantaBoost initialized (LWJGL stack capacity: {} KiB)",
                Configuration.STACK_SIZE.get(64));
    }
}
