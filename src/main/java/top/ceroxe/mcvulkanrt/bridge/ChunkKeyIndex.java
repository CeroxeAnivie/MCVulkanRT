package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Append-heavy concurrent chunk-key ownership index with snapshot-on-demand publication. */
final class ChunkKeyIndex {
    private final Set<ChunkKey> keys = ConcurrentHashMap.newKeySet();

    boolean add(ChunkKey key) { return keys.add(Objects.requireNonNull(key, "key")); }
    boolean remove(ChunkKey key) { return keys.remove(Objects.requireNonNull(key, "key")); }
    boolean contains(ChunkKey key) { return keys.contains(Objects.requireNonNull(key, "key")); }
    void clear() { keys.clear(); }
    int size() { return keys.size(); }
    Set<ChunkKey> snapshot() { return Set.copyOf(keys); }
}
