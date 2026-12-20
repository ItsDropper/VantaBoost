package dev.itsdropper.vantaboost.vulkan.core;

import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK13;

/** Pure Vulkan API-version and compatibility policy. */
public final class VulkanApiCompatibility {
    private VulkanApiCompatibility() {
    }

    /** Returns zero when the loader is below the backend's Vulkan 1.2 baseline. */
    public static int negotiateInstanceApiVersion(int loaderApiVersion) {
        if (loaderApiVersion < VK12.VK_API_VERSION_1_2) {
            return 0;
        }
        return Math.min(loaderApiVersion, VK13.VK_API_VERSION_1_3);
    }

    /** Device functionality is bounded by both the app's instance API and the physical device. */
    public static int effectiveDeviceApiVersion(int instanceApiVersion, int deviceApiVersion) {
        if (instanceApiVersion <= 0 || deviceApiVersion <= 0) {
            return 0;
        }
        return Math.min(instanceApiVersion, deviceApiVersion);
    }

    /** Vulkan 1.2 uses the KHR aliases for dynamic rendering and synchronization2. */
    /**
     * A failed 1.3 instance creation may be retried once at 1.2, but never below
     * the backend's minimum supported API version.
     */
    public static int lowerInstanceApiVersionAfterIncompatibleDriver(int attemptedApiVersion, int result) {
        if (result != -9 || attemptedApiVersion <= VK12.VK_API_VERSION_1_2) {
            return 0;
        }
        return VK12.VK_API_VERSION_1_2;
    }

    public static boolean requiresKhr13Extensions(int effectiveApiVersion) {
        return effectiveApiVersion >= VK12.VK_API_VERSION_1_2
                && effectiveApiVersion < VK13.VK_API_VERSION_1_3;
    }

    public static String formatVersion(int version) {
        if (version <= 0) {
            return "unavailable";
        }
        int major = version >>> 22;
        int minor = (version >>> 12) & 0x3ff;
        int patch = version & 0xfff;
        return major + "." + minor + "." + patch;
    }

    public static String describeVkResult(int result) {
        return switch (result) {
            case 0 -> "VK_SUCCESS";
            case -1 -> "VK_ERROR_OUT_OF_HOST_MEMORY";
            case -2 -> "VK_ERROR_OUT_OF_DEVICE_MEMORY";
            case -3 -> "VK_ERROR_INITIALIZATION_FAILED";
            case -7 -> "VK_ERROR_EXTENSION_NOT_PRESENT";
            case -8 -> "VK_ERROR_FEATURE_NOT_PRESENT";
            case -9 -> "VK_ERROR_INCOMPATIBLE_DRIVER";
            default -> "VkResult " + result;
        };
    }
}
