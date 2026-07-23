package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

import java.util.Objects;
import java.util.Set;

/**
 * Owns all bridge-local chunk ingress facts before they become a world
 * publication or immutable section source request.
 *
 * <p>The three queues describe mutually exclusive routing stages, not three
 * independent caches: foreground, resident-only, and pre-camera packet work.
 * A chunk cache retirement must therefore discard all three stages together,
 * along with source/background indices and packet-generation provenance. This
 * owner makes that atomic retirement rule explicit and testable.</p>
 */
final class MinecraftChunkIngressOwner<T> {
    private final PendingChunkReplacements<T> foreground = new PendingChunkReplacements<>();
    private final PendingChunkReplacements<T> resident = new PendingChunkReplacements<>();
    private final PendingChunkReplacements<T> unclassified = new PendingChunkReplacements<>();
    private final ChunkKeyIndex snapshotted = new ChunkKeyIndex();
    private final ChunkKeyIndex backgroundInvalidations = new ChunkKeyIndex();
    private final java.util.concurrent.ConcurrentHashMap<ChunkKey, Long> latestPacketGeneration =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<ChunkKey, Long> admittedPacketGeneration =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong backgroundPacketInvalidations =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong backgroundDeferredInvalidations =
            new java.util.concurrent.atomic.AtomicLong();
    private long nextPacketGeneration;

    PendingChunkReplacements<T> foreground() {
        return foreground;
    }

    PendingChunkReplacements<T> resident() {
        return resident;
    }

    PendingChunkReplacements<T> unclassified() {
        return unclassified;
    }

    boolean hasPendingSnapshot(ChunkKey key) {
        return foreground.contains(key) || resident.contains(key) || unclassified.contains(key);
    }

    boolean isSnapshotted(ChunkKey key) {
        return snapshotted.contains(Objects.requireNonNull(key, "key"));
    }

    void markSnapshotted(ChunkKey key) {
        snapshotted.add(Objects.requireNonNull(key, "key"));
    }

    void removeSnapshotted(ChunkKey key) {
        snapshotted.remove(Objects.requireNonNull(key, "key"));
    }

    void markBackgroundInvalidation(ChunkKey key) {
        backgroundInvalidations.add(Objects.requireNonNull(key, "key"));
    }

    void markBackgroundInvalidation(ChunkKey key, boolean deferred) {
        markBackgroundInvalidation(key);
        (deferred ? backgroundDeferredInvalidations : backgroundPacketInvalidations).incrementAndGet();
    }

    long backgroundPacketInvalidations() {
        return backgroundPacketInvalidations.get();
    }

    long backgroundDeferredInvalidations() {
        return backgroundDeferredInvalidations.get();
    }

    boolean consumeBackgroundInvalidation(ChunkKey key) {
        return backgroundInvalidations.remove(Objects.requireNonNull(key, "key"));
    }

    void removeBackgroundInvalidation(ChunkKey key) {
        backgroundInvalidations.remove(Objects.requireNonNull(key, "key"));
    }

    long recordPacket(ChunkKey key) {
        ChunkKey checked = Objects.requireNonNull(key, "key");
        long generation = Math.incrementExact(nextPacketGeneration);
        latestPacketGeneration.put(checked, generation);
        return generation;
    }

    PacketAdmissionKind recordForegroundPacketAdmission(ChunkKey key) {
        ChunkKey checked = Objects.requireNonNull(key, "key");
        Long generation = latestPacketGeneration.get(checked);
        Long previous = generation == null
                ? admittedPacketGeneration.get(checked)
                : admittedPacketGeneration.put(checked, generation);
        return classifyPacketAdmission(generation, previous);
    }

    static PacketAdmissionKind classifyPacketAdmission(Long generation, Long previousAdmission) {
        if (generation == null) {
            return PacketAdmissionKind.MISSING;
        }
        return previousAdmission == null || generation.longValue() > previousAdmission.longValue()
                ? PacketAdmissionKind.FRESH
                : PacketAdmissionKind.DUPLICATE;
    }

    /** Retires every deferred bridge fact for a cache-removed chunk. */
    void retireChunk(ChunkKey key) {
        ChunkKey checked = Objects.requireNonNull(key, "key");
        foreground.discard(checked);
        resident.discard(checked);
        unclassified.discard(checked);
        backgroundInvalidations.remove(checked);
        snapshotted.remove(checked);
        latestPacketGeneration.remove(checked);
        admittedPacketGeneration.remove(checked);
    }

    void reset() {
        foreground.clear();
        resident.clear();
        unclassified.clear();
        snapshotted.clear();
        backgroundInvalidations.clear();
        latestPacketGeneration.clear();
        admittedPacketGeneration.clear();
        backgroundPacketInvalidations.set(0L);
        backgroundDeferredInvalidations.set(0L);
        nextPacketGeneration = 0L;
    }

    Snapshot snapshot() {
        return new Snapshot(
                foreground.pendingChunks(),
                resident.pendingChunks(),
                unclassified.pendingChunks(),
                snapshotted.size(),
                backgroundInvalidations.size(),
                latestPacketGeneration.size(),
                admittedPacketGeneration.size()
        );
    }

    Set<ChunkKey> unclassifiedKeys() {
        return unclassified.snapshotKeys();
    }

    enum PacketAdmissionKind {
        MISSING,
        FRESH,
        DUPLICATE
    }

    record Snapshot(
            int foregroundPending,
            int residentPending,
            int unclassifiedPending,
            int snapshottedChunks,
            int backgroundInvalidations,
            int latestPacketGenerations,
            int admittedPacketGenerations
    ) {
    }
}
