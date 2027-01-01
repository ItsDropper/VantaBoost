package dev.itsdropper.vantaboost.vulkan.mc;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Stable identities for resident Sodium terrain regions.
 *
 * GPU records are immutable while a submission may reference them. Replaced and removed IDs are
 * returned to the free list only after SodiumTerrain retires the last referencing submission.
 */
final class TerrainRegionRegistry {
    static final class Entry {
        final int id;
        final float x, y, z;
        final long vertexBuffer, vertexOffset, vertexSize, vertexAddress;
        final long indexBuffer, indexOffset, indexSize, indexAddress;
        /** Sodium's own id for the region: where its section build times start. */
        final int regionId;
        boolean uploaded;
        int drawSlot = -1;
        int drawCount;
        int[] drawRecords;

        private Entry(int id, float x, float y, float z,
                      long vertexBuffer, long vertexOffset, long vertexSize, long vertexAddress,
                      long indexBuffer, long indexOffset, long indexSize, long indexAddress,
                      int regionId) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.z = z;
            this.vertexBuffer = vertexBuffer;
            this.vertexOffset = vertexOffset;
            this.vertexSize = vertexSize;
            this.vertexAddress = vertexAddress;
            this.indexBuffer = indexBuffer;
            this.indexOffset = indexOffset;
            this.indexSize = indexSize;
            this.indexAddress = indexAddress;
            this.regionId = regionId;
        }

        private boolean matches(float x, float y, float z,
                                long vertexBuffer, long vertexOffset, long vertexSize, long vertexAddress,
                                long indexBuffer, long indexOffset, long indexSize, long indexAddress,
                                int regionId) {
            return this.x == x && this.y == y && this.z == z
                    && this.vertexBuffer == vertexBuffer && this.vertexOffset == vertexOffset
                    && this.vertexSize == vertexSize && this.vertexAddress == vertexAddress
                    && this.indexBuffer == indexBuffer && this.indexOffset == indexOffset
                    && this.indexSize == indexSize && this.indexAddress == indexAddress
                    && this.regionId == regionId;
        }
    }

    private final Map<SodiumTessellation, Entry> entries = new IdentityHashMap<>();
    private final ArrayDeque<Integer> freeIds = new ArrayDeque<>();
    private int nextId;
    private long generation;

    Entry upsert(SodiumTessellation key, float x, float y, float z,
                 long vertexBuffer, long vertexOffset, long vertexSize, long vertexAddress,
                 long indexBuffer, long indexOffset, long indexSize, long indexAddress,
                 int regionId,
                 Consumer<Entry> retireEntry) {
        Entry current = entries.get(key);
        if (current != null && current.matches(x, y, z,
                vertexBuffer, vertexOffset, vertexSize, vertexAddress,
                indexBuffer, indexOffset, indexSize, indexAddress,
                regionId)) {
            return current;
        }

        int id = freeIds.isEmpty() ? nextId++ : freeIds.removeFirst();
        Entry replacement = new Entry(id, x, y, z,
                vertexBuffer, vertexOffset, vertexSize, vertexAddress,
                indexBuffer, indexOffset, indexSize, indexAddress,
                regionId);
        entries.put(key, replacement);
        if (current != null) {
            retireEntry.accept(current);
        }
        generation++;
        return replacement;
    }

    Entry remove(SodiumTessellation key) {
        Entry removed = entries.remove(key);
        if (removed == null) return null;
        generation++;
        return removed;
    }

    void release(int id) {
        if (id >= 0) freeIds.addLast(id);
    }

    void clear() {
        entries.clear();
        freeIds.clear();
        nextId = 0;
        generation++;
    }

    int size() {
        return entries.size();
    }

    int capacity() {
        return nextId;
    }

    long generation() {
        return generation;
    }
}
