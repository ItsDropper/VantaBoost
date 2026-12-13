package dev.itsdropper.vantaboost.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRPushDescriptor;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Features;
import org.lwjgl.vulkan.VkQueueFamilyProperties;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.HashSet;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.net.URI;
import net.fabricmc.loader.api.FabricLoader;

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
        if (!GLFWVulkan.glfwVulkanSupported()) {
            return unavailable("GLFW reports that no Vulkan loader is available");
        }

        boolean vulkanCreated = false;
        VkInstance instance = null;
        try {
            VK.create();
            vulkanCreated = true;

            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer requiredExtensions = GLFWVulkan.glfwGetRequiredInstanceExtensions();
                if (requiredExtensions == null || !requiredExtensions.hasRemaining()) {
                    return unavailable("GLFW did not provide the required Vulkan instance extensions");
                }

                VkApplicationInfo application = VkApplicationInfo.calloc(stack)
                        .sType$Default()
                        .pApplicationName(stack.UTF8("VantaBoost Vulkan preflight"))
                        .apiVersion(VK13.VK_API_VERSION_1_3);

                VkInstanceCreateInfo createInfo = VkInstanceCreateInfo.calloc(stack)
                        .sType$Default()
                        .pApplicationInfo(application)
                        .ppEnabledExtensionNames(requiredExtensions);

                PointerBuffer instancePointer = stack.mallocPointer(1);
                int createResult = VK10.vkCreateInstance(createInfo, null, instancePointer);
                if (createResult != VK10.VK_SUCCESS) {
                    return unavailable("vkCreateInstance failed with VkResult " + createResult);
                }
                instance = new VkInstance(instancePointer.get(0), createInfo);

                IntBuffer deviceCount = stack.mallocInt(1);
                int enumerateResult = VK10.vkEnumeratePhysicalDevices(instance, deviceCount, null);
                if (enumerateResult != VK10.VK_SUCCESS || deviceCount.get(0) == 0) {
                    return unavailable("No Vulkan physical devices were enumerated (VkResult "
                            + enumerateResult + ")");
                }

                PointerBuffer physicalDevicePointers = stack.mallocPointer(deviceCount.get(0));
                enumerateResult = VK10.vkEnumeratePhysicalDevices(instance, deviceCount, physicalDevicePointers);
                if (enumerateResult != VK10.VK_SUCCESS) {
                    return unavailable("Physical-device enumeration failed with VkResult " + enumerateResult);
                }

                Candidate best = null;
                String lastRejection = "No Vulkan 1.3 graphics device was found";
                for (int i = 0; i < physicalDevicePointers.capacity(); i++) {
                    VkPhysicalDevice physicalDevice =
                            new VkPhysicalDevice(physicalDevicePointers.get(i), instance);
                    VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
                    VK10.vkGetPhysicalDeviceProperties(physicalDevice, properties);

                    String rejection = rejectionReason(physicalDevice, properties, stack);
                    if (rejection != null) {
                        lastRejection = properties.deviceNameString() + ": " + rejection;
                        continue;
                    }

                    int score = switch (properties.deviceType()) {
                        case VK10.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU -> 3;
                        case VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU -> 2;
                        case VK10.VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU -> 1;
                        default -> 0;
                    };
                    Candidate candidate = new Candidate(properties.deviceNameString(), properties.apiVersion(), score);
                    if (best == null || candidate.score() > best.score()) {
                        best = candidate;
                    }
                }

                if (best == null) {
                    return unavailable(lastRejection);
                }
                return new Result(true, best.name(), best.apiVersion(), "Required Vulkan 1.3 baseline is present");
            }
        } catch (Exception | LinkageError exception) {
            return unavailable(exception.getClass().getSimpleName() + ": " + exception.getMessage());
        } finally {
            if (instance != null) {
                VK10.vkDestroyInstance(instance, null);
            }
            if (vulkanCreated) {
                VK.destroy();
            }
        }
    }

    private static String rejectionReason(
            VkPhysicalDevice physicalDevice,
            VkPhysicalDeviceProperties properties,
            MemoryStack stack
    ) {
        if (properties.apiVersion() < VK13.VK_API_VERSION_1_3) {
            return "requires Vulkan 1.3, device exposes " + formatVersion(properties.apiVersion());
        }

        Set<String> extensions = deviceExtensions(physicalDevice, stack);
        if (!extensions.contains(KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME)) {
            return "missing VK_KHR_swapchain";
        }
        if (!extensions.contains(KHRPushDescriptor.VK_KHR_PUSH_DESCRIPTOR_EXTENSION_NAME)) {
            return "missing VK_KHR_push_descriptor";
        }

        VkPhysicalDeviceVulkan13Features features13 = VkPhysicalDeviceVulkan13Features.calloc(stack)
                .sType$Default();
        VkPhysicalDeviceVulkan12Features features12 = VkPhysicalDeviceVulkan12Features.calloc(stack)
                .sType$Default()
                .pNext(features13.address());
        VkPhysicalDeviceVulkan11Features features11 = VkPhysicalDeviceVulkan11Features.calloc(stack)
                .sType$Default()
                .pNext(features12.address());
        VkPhysicalDeviceFeatures2 features = VkPhysicalDeviceFeatures2.calloc(stack)
                .sType$Default()
                .pNext(features11.address());
        VK11.vkGetPhysicalDeviceFeatures2(physicalDevice, features);

        if (!features13.dynamicRendering()) {
            return "missing Vulkan 1.3 dynamicRendering feature";
        }
        if (!features13.synchronization2()) {
            return "missing Vulkan 1.3 synchronization2 feature";
        }
        if (!features12.timelineSemaphore()) {
            return "missing timelineSemaphore feature";
        }
        if (!features12.hostQueryReset()) {
            return "missing hostQueryReset feature";
        }
        if (!features11.shaderDrawParameters()) {
            return "missing shaderDrawParameters feature";
        }

        IntBuffer queueCount = stack.mallocInt(1);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physicalDevice, queueCount, null);
        VkQueueFamilyProperties.Buffer queues = VkQueueFamilyProperties.malloc(queueCount.get(0), stack);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physicalDevice, queueCount, queues);
        for (int i = 0; i < queues.capacity(); i++) {
            if (queues.get(i).queueCount() > 0
                    && (queues.get(i).queueFlags() & VK10.VK_QUEUE_GRAPHICS_BIT) != 0) {
                return null;
            }
        }
        return "no graphics-capable queue family";
    }

    private static Set<String> deviceExtensions(VkPhysicalDevice physicalDevice, MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        int result = VK10.vkEnumerateDeviceExtensionProperties(physicalDevice, (ByteBuffer) null, count, null);
        if (result != VK10.VK_SUCCESS || count.get(0) == 0) {
            return Set.of();
        }

        VkExtensionProperties.Buffer properties = VkExtensionProperties.malloc(count.get(0), stack);
        result = VK10.vkEnumerateDeviceExtensionProperties(physicalDevice, (ByteBuffer) null, count, properties);
        if (result != VK10.VK_SUCCESS) {
            return Set.of();
        }

        Set<String> names = new HashSet<>();
        for (int i = 0; i < properties.capacity(); i++) {
            names.add(properties.get(i).extensionNameString());
        }
        return names;
    }

    private static Result unavailable(String reason) {
        return new Result(false, "", 0, reason);
    }

    private static String formatVersion(int version) {
        int major = version >>> 22;
        int minor = (version >>> 12) & 0x3ff;
        int patch = version & 0xfff;
        return major + "." + minor + "." + patch;
    }

    private record Candidate(String name, int apiVersion, int score) {
    }
}
