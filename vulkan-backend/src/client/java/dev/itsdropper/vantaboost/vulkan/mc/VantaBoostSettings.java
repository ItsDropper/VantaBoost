package dev.itsdropper.vantaboost.vulkan.mc;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.LoggerFactory;

/** Runtime switches exposed through Vanta Client and persisted in config/vantaboost.properties. */
public final class VantaBoostSettings {
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("vantaboost.properties");
    // The experimental task/mesh terrain path caused VK_ERROR_DEVICE_LOST on real hardware.
    // Keep the known-good indexed terrain renderer as the default until mesh output is validated.
    private static volatile boolean gpuMeshPath = false;

    private VantaBoostSettings() {}

    /** Called once during the backend's normal client initialization, not from the API descriptor factory. */
    public static void load() {
        Properties properties = new Properties();
        if (Files.isRegularFile(FILE)) {
            try (InputStream input = Files.newInputStream(FILE)) {
                properties.load(input);
                gpuMeshPath = Boolean.parseBoolean(properties.getProperty("gpuMeshPath", "false"));
            } catch (IOException error) {
                LoggerFactory.getLogger("vantaboost-vulkan").warn("Could not load VantaBoost settings", error);
            }
        }
    }

    public static boolean gpuMeshPath() {
        return gpuMeshPath;
    }

    public static void setGpuMeshPath(boolean enabled) {
        gpuMeshPath = enabled;
        Properties properties = new Properties();
        properties.setProperty("gpuMeshPath", Boolean.toString(enabled));
        Path temporary = FILE.resolveSibling(FILE.getFileName() + ".tmp");
        try {
            Files.createDirectories(FILE.getParent());
            try (OutputStream output = Files.newOutputStream(temporary)) {
                properties.store(output, "VantaBoost renderer settings");
            }
            try {
                Files.move(temporary, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicMoveUnsupported) {
                Files.move(temporary, FILE, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            LoggerFactory.getLogger("vantaboost-vulkan").warn("Could not save VantaBoost settings", error);
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // Keep the original persistence error as the useful diagnostic.
            }
        }
    }
}
