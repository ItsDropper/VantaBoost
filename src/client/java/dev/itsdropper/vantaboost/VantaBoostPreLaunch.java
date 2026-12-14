package dev.itsdropper.vantaboost;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

/**
 * Runs before regular Fabric mod initialization so LWJGL's thread-local MemoryStack
 * sees the enlarged capacity on its first initialization.
 *
 * Keep this class free of LWJGL references: touching MemoryStack or Configuration
 * here would defeat the purpose of setting the system property first.
 */
public final class VantaBoostPreLaunch implements PreLaunchEntrypoint {
    @Override
    public void onPreLaunch() {
        String configured = System.getProperty("org.lwjgl.system.stackSize");
        try {
            if (configured == null || Integer.parseInt(configured) < 256) {
                System.setProperty("org.lwjgl.system.stackSize", "256");
            }
        } catch (NumberFormatException ignored) {
            System.setProperty("org.lwjgl.system.stackSize", "256");
        }
    }
}
