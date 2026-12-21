package dev.itsdropper.vantaboost.optimization.vulkan;

import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persistent {@code VkPipelineCache} for vanilla's Vulkan backend, which compiles every
 * graphics pipeline without one. The driver validates the stored blob (vendor, device and
 * driver UUID) and ignores it if it does not match, so a stale file only costs a cold start.
 * Every failure path falls back to vanilla behavior (no cache).
 */
public final class VulkanPipelineCache {
    private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost");
    private static final long MAX_BYTES = 128L << 20;
    private static final Map<Long, Long> CACHES = new ConcurrentHashMap<>();

    private VulkanPipelineCache() {
    }

    /** Cache handle for this device, or 0 (no cache) if it could not be created. */
    public static long handleFor(VkDevice device) {
        try {
            return CACHES.computeIfAbsent(device.address(), address -> create(device));
        } catch (RuntimeException | LinkageError error) {
            LOGGER.warn("Vulkan pipeline cache unavailable", error);
            return 0L;
        }
    }

    /** Writes the cache to disk and destroys it. Call before the device is destroyed. */
    public static void saveAndDestroy(VkDevice device) {
        Long handle = CACHES.remove(device.address());
        if (handle == null || handle == 0L) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer size = stack.callocPointer(1);
            if (VK10.vkGetPipelineCacheData(device, handle, size, null) == VK10.VK_SUCCESS
                    && size.get(0) > 0 && size.get(0) <= MAX_BYTES) {
                ByteBuffer data = MemoryUtil.memAlloc((int) size.get(0));
                try {
                    if (VK10.vkGetPipelineCacheData(device, handle, size, data) == VK10.VK_SUCCESS) {
                        data.limit((int) size.get(0));
                        write(data);
                    }
                } finally {
                    MemoryUtil.memFree(data);
                }
            }
        } catch (IOException | RuntimeException error) {
            LOGGER.warn("Could not save the Vulkan pipeline cache", error);
        } finally {
            VK10.vkDestroyPipelineCache(device, handle, null);
        }
    }

    private static long create(VkDevice device) {
        ByteBuffer initial = null;
        try {
            Path file = file();
            if (Files.isRegularFile(file)) {
                long size = Files.size(file);
                if (size > 0 && size <= MAX_BYTES) {
                    byte[] bytes = Files.readAllBytes(file);
                    initial = MemoryUtil.memAlloc(bytes.length);
                    initial.put(bytes).flip();
                }
            }
        } catch (IOException | RuntimeException error) {
            LOGGER.warn("Could not read the Vulkan pipeline cache", error);
        }
        try {
            long handle = createHandle(device, initial);
            if (handle == 0L && initial != null) {
                handle = createHandle(device, null);
            }
            LOGGER.info("Vulkan pipeline cache ready ({} bytes of stored data)",
                    initial == null ? 0 : initial.remaining());
            return handle;
        } finally {
            if (initial != null) {
                MemoryUtil.memFree(initial);
            }
        }
    }

    private static long createHandle(VkDevice device, ByteBuffer initial) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineCacheCreateInfo info = VkPipelineCacheCreateInfo.calloc(stack).sType$Default();
            if (initial != null) {
                info.pInitialData(initial);
            }
            LongBuffer out = stack.callocLong(1);
            return VK10.vkCreatePipelineCache(device, info, null, out) == VK10.VK_SUCCESS ? out.get(0) : 0L;
        }
    }

    private static void write(ByteBuffer data) throws IOException {
        Path file = file();
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try (var channel = java.nio.channels.FileChannel.open(temp,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE,
                java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
            while (data.hasRemaining()) {
                channel.write(data);
            }
        }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static Path file() {
        return FabricLoader.getInstance().getGameDir().resolve(".vantaboost").resolve("vulkan-pipeline-cache.bin");
    }
}
