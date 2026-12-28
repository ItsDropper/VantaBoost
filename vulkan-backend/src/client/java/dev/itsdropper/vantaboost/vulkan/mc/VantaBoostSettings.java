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
    private static final String GPU_MESH_PATH_PROPERTY = "gpuMeshPathQuadExpansion";
    // The indexed renderer is the known-good path. The mesh path stays opt-in until it has been
    // run and benchmarked on real GPUs.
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
        // A new opt-in key prevents stale configurations from re-enabling an older mesh
        // shader implementation.
        gpuMeshPath = readGpuMeshPath(properties);
        LoggerFactory.getLogger("vantaboost-vulkan").info(
                "GPU-driven terrain path {} (config key: {})",
                gpuMeshPath ? "enabled by user preference" : "disabled by default or user preference",
                GPU_MESH_PATH_PROPERTY);
    }

    static boolean readGpuMeshPath(Properties properties) {
        return Boolean.parseBoolean(properties.getProperty(GPU_MESH_PATH_PROPERTY, "false"));
    }

    public static boolean gpuMeshPath() {
        return gpuMeshPath;
    }

    public static void setGpuMeshPath(boolean enabled) {
        // An explicit user choice is applied immediately and persisted.
        Properties properties = new Properties();
        gpuMeshPath = enabled;
        properties.setProperty(GPU_MESH_PATH_PROPERTY, Boolean.toString(enabled));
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
