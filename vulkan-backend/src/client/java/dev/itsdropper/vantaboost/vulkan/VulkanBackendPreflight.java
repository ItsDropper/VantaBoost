package dev.itsdropper.vantaboost.vulkan;

import dev.itsdropper.vantaboost.vulkan.core.VkCore;
import dev.itsdropper.vantaboost.vulkan.core.VulkanApiCompatibility;
import net.fabricmc.loader.api.FabricLoader;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Opt-in Vulkan preflight for the eventual 1.21.11 backend.
 *
 * This deliberately does not create a surface, device, swapchain, or render context.
 * It only verifies that the loader and a physical device expose the baseline features
 * required by VantaBoost's planned renderer. Minecraft continues using OpenGL.
 */
public final class VulkanBackendPreflight {
    private VulkanBackendPreflight() {
    }

    public record Result(boolean supported, String deviceName, int apiVersion, String reason) {
        public String apiVersionString() {
            int major = apiVersion >>> 22;
            int minor = (apiVersion >>> 12) & 0x3ff;
            int patch = apiVersion & 0xfff;
            return major + "." + minor + "." + patch;
        }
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
            int requestedApiVersion = VkCore.requestedInstanceApiVersion();
            if (requestedApiVersion == 0) {
                return unavailable("Vulkan 1.2 or newer is required; loader exposes an older API version");
            }
            String rejection = VkCore.probe();
            if (rejection != null) {
                return unavailable(rejection);
            }
            return new Result(true, "Compatible Vulkan device", requestedApiVersion,
                    "Vulkan " + VulkanApiCompatibility.formatVersion(requestedApiVersion)
                            + " instance request and required device capabilities passed");
        } catch (RuntimeException | LinkageError error) {
            return unavailable(error.getClass().getSimpleName()
                    + (error.getMessage() == null ? "" : ": " + error.getMessage()));
        }
    }

    private static Result unavailable(String reason) {
        return new Result(false, "", 0, reason);
    }

}