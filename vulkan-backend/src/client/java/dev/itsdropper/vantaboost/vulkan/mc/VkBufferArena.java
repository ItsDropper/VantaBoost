package dev.itsdropper.vantaboost.vulkan.mc;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import dev.itsdropper.vantaboost.vulkan.core.VkCore;

import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

/**
 * Reusable device-local buffer storage. Allocations share backing VkBuffers; freeing is the caller's
 * responsibility to defer until the last submission that references an allocation has completed.
 *
 * This first-generation arena deliberately grows by adding pages rather than moving live allocations.
 */
final class VkBufferArena implements AutoCloseable {
    private static final long PAGE_SIZE = 16L * 1024 * 1024;
    private static final long ALIGNMENT = 256;

    static final class Allocation {
        final Page page;
        final long offset;
        final long size;

        private Allocation(Page page, long offset, long size) {
            this.page = page;
            this.offset = offset;
            this.size = size;
        }

        long buffer() { return page.buffer.handle(); }

        /** Device address of this allocation's first byte, or zero on devices without the optional feature. */
        long deviceAddress() {
            return page.deviceAddress == 0 ? 0 : page.deviceAddress + offset;
        }
    }

    private static final class Page {
        final VkCore.Buffer buffer;
        final long deviceAddress;
        final TreeMap<Long, Long> free = new TreeMap<>();
        final long size;

        Page(VkCore core, VkCore.Buffer buffer, long size) {
            this.buffer = buffer;
            this.size = size;
            this.deviceAddress = core.bufferDeviceAddress(buffer.handle());
            free.put(0L, size);
        }

        Allocation allocate(long size) {
            for (Map.Entry<Long, Long> entry : free.entrySet()) {
                long start = entry.getKey();
                long length = entry.getValue();
                long aligned = align(start);
                long padding = aligned - start;
                if (length - padding < size) continue;
                free.remove(start);
                if (padding > 0) free.put(start, padding);
                long end = aligned + size;
                long remainder = start + length - end;
                if (remainder > 0) free.put(end, remainder);
                return new Allocation(this, aligned, size);
            }
            return null;
        }

        void release(long offset, long size) {
            long start = offset;
            long length = size;
            Map.Entry<Long, Long> lower = free.floorEntry(start);
            if (lower != null && lower.getKey() + lower.getValue() == start) {
                start = lower.getKey();
                length += lower.getValue();
                free.remove(lower.getKey());
            }
            Map.Entry<Long, Long> higher = free.ceilingEntry(start);
            if (higher != null && start + length == higher.getKey()) {
                length += higher.getValue();
                free.remove(higher.getKey());
            }
            free.put(start, length);
        }

        boolean isEmpty() {
            return free.size() == 1 && free.firstEntry().getKey() == 0L && free.firstEntry().getValue() == size;
        }
    }

    /** Fully free pages kept for reuse; any further empty page is returned to the device. */
    static final int SPARE_EMPTY_PAGES = 1;

    static boolean shouldReleasePage(boolean pageEmpty, int otherEmptyPages) {
        return pageEmpty && otherEmptyPages >= SPARE_EMPTY_PAGES;
    }

    private final VkCore core;
    private final int usage;
    private final List<Page> pages = new ArrayList<>();
    private boolean closed;

    VkBufferArena(VkCore core, int usage) {
        this.core = core;
        this.usage = usage | (core.bufferDeviceAddress ? VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT : 0);
    }

    static boolean canReuseAllocation(long capacity, long requested, boolean ringBacked) {
        return !ringBacked && capacity >= requested && requested > 0;
    }

    Allocation allocate(long requested) {
        if (closed) throw new IllegalStateException("Buffer arena is closed");
        if (requested <= 0) throw new IllegalArgumentException("Allocation size must be positive");
        long size = align(requested);
        for (Page page : pages) {
            Allocation allocation = page.allocate(size);
            if (allocation != null) return allocation;
        }
        long pageSize = Math.max(PAGE_SIZE, size);
        Page page = new Page(core, core.createBuffer(pageSize, usage, false), pageSize);
        pages.add(page);
        Allocation allocation = page.allocate(size);
        if (allocation == null) throw new IllegalStateException("New arena page could not satisfy allocation");
        return allocation;
    }

    void release(Allocation allocation) {
        if (allocation == null) return;
        if (closed) return;
        Page page = allocation.page;
        page.release(allocation.offset, allocation.size);
        // Callers defer release() until the GPU is done with the allocation, so an empty page is
        // unreferenced here. Without this, pages only ever accumulate over a long session.
        if (page.isEmpty()) {
            int otherEmpty = 0;
            for (Page other : pages) {
                if (other != page && other.isEmpty()) otherEmpty++;
            }
            if (shouldReleasePage(true, otherEmpty)) {
                pages.remove(page);
                core.destroy(page.buffer);
            }
        }
    }

    private static long align(long value) {
        return (value + ALIGNMENT - 1) & -ALIGNMENT;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        for (Page page : pages) core.destroy(page.buffer);
        pages.clear();
    }
}
