package dev.itsdropper.vantaboost.vulkan;

import dev.itsdropper.vantaboost.vulkan.core.VkCore;
import net.fabricmc.loader.api.FabricLoader;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Optional capability preflight for the Minecraft 1.21.11 Vulkan backend.
 *
 * This creates a temporary Vulkan instance and enumerates physical devices, device
 * extensions, required features, and a graphics/presentation queue. It deliberately
 * does not create a logical device, swapchain, or render context. A successful result
 * is therefore a capability check, not a guarantee that full device initialization
 * or rendering will succeed. Minecraft remains on OpenGL when this diagnostic runs.
 */
public final class VulkanBackendPreflight {
    private VulkanBackendPreflight() {
    }

    public record Result(boolean supported, String reason) {
    }

    /** Copies the loaded backend jar into the instance-local .vantaboost folder for inspection/reuse. */
    public static void installIntoInstanceFolder() {
        try {
            URI location = VulkanBackendPreflight.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            Path source = Path.of(location);
            if (!Files.isRegularFile(source) || !source.getFileName().toString().endsWith(".jar")) {
                return; // In a development run the backend is loaded from compiled classes.
            }
            Path directory = FabricLoader.getInstance().getGameDir().resolve(".vantaboost");
            Files.createDirectories(directory);
            Path target = directory.resolve("vantaboost-vulkan.jar");
            if (Files.isRegularFile(target) && Files.size(target) == Files.size(source)
                    && Files.mismatch(target, source) == -1) {
                return;
            }
            Path temporary = directory.resolve("vantaboost-vulkan.jar.tmp");
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception error) {
            throw new IllegalStateException("Could not install Vulkan backend into the instance .vantaboost folder", error);
        }
    }

    public static Result probe() {
        try {
            String rejection = VkCore.probe();
            return rejection == null
                    ? new Result(true, "A compatible Vulkan device and presentation queue were found")
                    : unavailable(rejection);
        } catch (RuntimeException | LinkageError error) {
            return unavailable(error.getClass().getSimpleName()
                    + (error.getMessage() == null ? "" : ": " + error.getMessage()));
        }
    }

    private static Result unavailable(String reason) {
        return new Result(false, reason);
    }

}
