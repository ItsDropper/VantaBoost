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
    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("vantaboost.properties");
    }
    private static final String GPU_MESH_PATH_PROPERTY = "gpuMeshPathExperimental";
    // The indexed renderer is the known-good path. Mesh shaders remain an explicit experiment
    // until the prior VK_ERROR_DEVICE_LOST / missing-terrain regression is verified on hardware.
    private static volatile boolean gpuMeshPath = false;

    private VantaBoostSettings() {}

    /** Called once during the backend's normal client initialization, not from the API descriptor factory. */
    public static void load() {
        Properties properties = new Properties();
        Path file = file();
        if (Files.isRegularFile(file)) {
            try (InputStream input = Files.newInputStream(file)) {
                properties.load(input);
            } catch (IOException error) {
                LoggerFactory.getLogger("vantaboost-vulkan").warn("Could not load VantaBoost settings", error);
            }
        }
        // GPU mesh terrain is temporarily hard-disabled: it can submit thousands of task
        // groups while producing no visible terrain on affected drivers. Keep the indexed
        // Sodium path active until mesh output has been verified on real hardware.
        boolean requestedMeshPath = readGpuMeshPath(properties);
        gpuMeshPath = false;
        if (requestedMeshPath) {
            LoggerFactory.getLogger("vantaboost-vulkan").warn(
                    "GPU mesh terrain is temporarily disabled because its output is not yet verified; using indexed terrain rendering");
        }
    }

    static boolean readGpuMeshPath(Properties properties) {
        return Boolean.parseBoolean(properties.getProperty(GPU_MESH_PATH_PROPERTY, "false"));
    }

    public static boolean gpuMeshPath() {
        return gpuMeshPath;
    }

    public static void setGpuMeshPath(boolean enabled) {
        // Do not allow UI/config changes to reactivate the currently broken mesh path.
        gpuMeshPath = false;
        Properties properties = new Properties();
        properties.setProperty(GPU_MESH_PATH_PROPERTY, "false");
        if (enabled) {
            LoggerFactory.getLogger("vantaboost-vulkan").warn(
                    "GPU mesh terrain cannot be enabled in this build; indexed terrain rendering remains active");
        }
        Path file = file();
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream output = Files.newOutputStream(temporary)) {
                properties.store(output, "VantaBoost renderer settings");
            }
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicMoveUnsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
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
