package dev.itsdropper.vantaboost.vulkan.mc;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Persistent identity and residency metadata for Sodium terrain regions.
 *
 * Sodium exposes a region tessellation and its current multi-draw batch at submission time. It does not expose
 * permanent per-section geometry handles here, so entries deliberately describe region batches rather than
 * pretending that a region is one independently addressable chunk section.
 *
 * The stable IDs and dirty generation are the input contract for the GPU visibility/dispatch stages.
 */
final class TerrainRegionRegistry {
    static final class Entry {
        final int id;
        float x, y, z;
        int drawCount;
        long vertexBuffer, vertexOffset, vertexSize;
        long indexBuffer, indexOffset, indexSize;
        long chunkBuffer, chunkOffset, chunkSize;
        long generation;

        private Entry(int id) {
            this.id = id;
        }

        boolean update(float x, float y, float z, int drawCount,
                       long vertexBuffer, long vertexOffset, long vertexSize,
                       long indexBuffer, long indexOffset, long indexSize,
                       long chunkBuffer, long chunkOffset, long chunkSize) {
            if (this.x == x && this.y == y && this.z == z && this.drawCount == drawCount
                    && this.vertexBuffer == vertexBuffer && this.vertexOffset == vertexOffset
                    && this.vertexSize == vertexSize && this.indexBuffer == indexBuffer
                    && this.indexOffset == indexOffset && this.indexSize == indexSize
                    && this.chunkBuffer == chunkBuffer && this.chunkOffset == chunkOffset
                    && this.chunkSize == chunkSize) {
                return false;
            }
            this.x = x;
            this.y = y;
            this.z = z;
            this.drawCount = drawCount;
            this.vertexBuffer = vertexBuffer;
            this.vertexOffset = vertexOffset;
            this.vertexSize = vertexSize;
            this.indexBuffer = indexBuffer;
            this.indexOffset = indexOffset;
            this.indexSize = indexSize;
            this.chunkBuffer = chunkBuffer;
            this.chunkOffset = chunkOffset;
            this.chunkSize = chunkSize;
            generation++;
            return true;
        }
    }

    private final Map<SodiumTessellation, Entry> entries = new IdentityHashMap<>();
    private final ArrayDeque<Integer> freeIds = new ArrayDeque<>();
    private int nextId;
    private long generation;

    Entry upsert(SodiumTessellation key, float x, float y, float z, int drawCount,
                 long vertexBuffer, long vertexOffset, long vertexSize,
                 long indexBuffer, long indexOffset, long indexSize,
                 long chunkBuffer, long chunkOffset, long chunkSize) {
        Entry entry = entries.get(key);
        if (entry == null) {
            int id = freeIds.isEmpty() ? nextId++ : freeIds.removeFirst();
            entry = new Entry(id);
            entries.put(key, entry);
        }
        if (entry.update(x, y, z, drawCount, vertexBuffer, vertexOffset, vertexSize,
                indexBuffer, indexOffset, indexSize, chunkBuffer, chunkOffset, chunkSize)) {
            generation++;
        }
        return entry;
    }

    void remove(SodiumTessellation key) {
        Entry removed = entries.remove(key);
        if (removed != null) {
            freeIds.addLast(removed.id);
            generation++;
        }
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
