package top.ceroxe.mcvulkanrt.integration.scene;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import top.ceroxe.rt.renderer.api.TextureAsset;

import java.util.Arrays;
import java.util.Objects;

/** Fixed-capacity latest-texture owner; one resource generation may be pending at a time. */
final class RtSceneTextureUpdateQueue {
    private final TextureAsset[] textures;
    private final Long2IntOpenHashMap indexById = new Long2IntOpenHashMap();
    private long resourceGeneration;
    private int size;
    private int maximumSize;
    private long coalesced;
    private long backpressure;
    private long staleGenerations;

    RtSceneTextureUpdateQueue(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("texture capacity must be positive");
        textures = new TextureAsset[capacity];
        indexById.defaultReturnValue(-1);
    }

    boolean offer(long generation, TextureAsset texture) {
        Objects.requireNonNull(texture, "texture");
        if (generation <= 0L) return false;
        if (size != 0 && resourceGeneration != generation) {
            clear();
            staleGenerations++;
        }
        resourceGeneration = generation;
        int existing = indexById.get(texture.id());
        if (existing >= 0) {
            textures[existing] = texture;
            coalesced++;
            return true;
        }
        if (size == textures.length) {
            backpressure++;
            return false;
        }
        textures[size] = texture;
        indexById.put(texture.id(), size);
        size++;
        maximumSize = Math.max(maximumSize, size);
        return true;
    }

    Drain drain(long acceptedGeneration, int limit) {
        if (limit <= 0 || size == 0 || resourceGeneration != acceptedGeneration) {
            return Drain.EMPTY;
        }
        int count = Math.min(size, limit);
        TextureAsset[] drained = new TextureAsset[count];
        for (int output = 0; output < count; output++) {
            int index = --size;
            TextureAsset texture = textures[index];
            textures[index] = null;
            indexById.remove(texture.id());
            drained[output] = texture;
        }
        if (size == 0) resourceGeneration = 0L;
        return new Drain(drained, acceptedGeneration);
    }

    void requeueIfAbsent(long generation, TextureAsset[] updates) {
        for (TextureAsset update : updates) {
            if (update == null) continue;
            if (size != 0 && resourceGeneration != generation) return;
            if (indexById.containsKey(update.id())) continue;
            if (!offer(generation, update)) {
                throw new IllegalStateException("texture update requeue exceeded its fixed capacity");
            }
        }
    }

    void clear() {
        Arrays.fill(textures, 0, size, null);
        indexById.clear();
        size = 0;
        resourceGeneration = 0L;
    }

    int size() { return size; }
    int maximumSize() { return maximumSize; }
    long coalesced() { return coalesced; }
    long backpressure() { return backpressure; }
    long staleGenerations() { return staleGenerations; }

    record Drain(TextureAsset[] textures, long resourceGeneration) {
        private static final Drain EMPTY = new Drain(new TextureAsset[0], 0L);
    }
}
