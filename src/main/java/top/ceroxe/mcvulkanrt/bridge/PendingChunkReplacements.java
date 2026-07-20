package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Coalescing chunk-ingress queue with bounded camera priority and FIFO fairness.
 * Producer updates remain O(1); immutable key snapshots are rebuilt only after membership changes.
 */
final class PendingChunkReplacements<T> {
    private static final int FAIR_DRAIN_INTERVAL = 8;
    private static final int FAIR_QUOTA_DIVISOR = 8;

    private final Long2ObjectLinkedOpenHashMap<PendingChunk<T>> pendingChunks =
            new Long2ObjectLinkedOpenHashMap<>();
    private Set<ChunkKey> cachedKeySnapshot = Set.of();
    private boolean keySnapshotDirty;
    private long nextPendingSequence = 1L;
    private long cameraPriorityDrainFrames;

    synchronized void enqueue(ChunkKey key, T value, boolean requiresSourceRefresh) {
        enqueue(key, value, requiresSourceRefresh, TerrainIngressSource.UNKNOWN);
    }

    synchronized void enqueue(ChunkKey key, T value, boolean requiresSourceRefresh, int sourceFlags) {
        if (key == null || value == null) {
            throw new IllegalArgumentException("pending chunk replacement requires key and value");
        }
        if (sourceFlags == 0) {
            throw new IllegalArgumentException("pending chunk replacement requires a source");
        }
        long packedKey = key.packed();
        PendingChunk<T> previous = pendingChunks.get(packedKey);
        long sequence = previous == null ? nextPendingSequence() : previous.sequence();
        pendingChunks.put(
                packedKey,
                new PendingChunk<>(
                        key,
                        value,
                        requiresSourceRefresh || (previous != null && previous.requiresSourceRefresh()),
                        sourceFlags | (previous == null ? 0 : previous.sourceFlags()),
                        sequence,
                        previous == null ? System.nanoTime() : previous.queuedNanos()
                )
        );
        keySnapshotDirty |= previous == null;
    }

    synchronized void discard(ChunkKey key) {
        if (key != null && pendingChunks.remove(key.packed()) != null) {
            keySnapshotDirty = true;
        }
    }

    synchronized List<PendingChunk<T>> drain(int maxChunks, RendererFrameState frameState) {
        if (maxChunks < 0) {
            throw new IllegalArgumentException("maxChunks must not be negative");
        }
        int selectedCount = Math.min(maxChunks, pendingChunks.size());
        if (selectedCount <= 0) return List.of();

        List<ChunkKey> selectedKeys = selectPendingChunkKeys(selectedCount, frameState);
        List<PendingChunk<T>> selectedChunks = new ArrayList<>(selectedKeys.size());
        for (ChunkKey key : selectedKeys) {
            PendingChunk<T> pending = pendingChunks.remove(key.packed());
            if (pending != null) selectedChunks.add(pending);
        }
        keySnapshotDirty |= !selectedChunks.isEmpty();
        return selectedChunks;
    }

    synchronized PendingChunk<T> drainOne(RendererFrameState frameState) {
        List<PendingChunk<T>> selected = drain(1, frameState);
        return selected.isEmpty() ? null : selected.get(0);
    }

    synchronized int pendingChunks() {
        return pendingChunks.size();
    }

    synchronized Set<ChunkKey> snapshotKeys() {
        if (keySnapshotDirty) {
            LinkedHashSet<ChunkKey> keys = new LinkedHashSet<>(pendingChunks.size());
            for (PendingChunk<T> pending : pendingChunks.values()) keys.add(pending.key());
            cachedKeySnapshot = Collections.unmodifiableSet(keys);
            keySnapshotDirty = false;
        }
        return cachedKeySnapshot;
    }

    synchronized boolean hasPending() {
        return !pendingChunks.isEmpty();
    }

    synchronized boolean contains(int chunkX, int chunkZ) {
        return pendingChunks.containsKey(ChunkKey.pack(chunkX, chunkZ));
    }

    synchronized boolean contains(ChunkKey key) {
        return key != null && contains(key.x(), key.z());
    }

    synchronized void clear() {
        pendingChunks.clear();
        cachedKeySnapshot = Set.of();
        keySnapshotDirty = false;
        nextPendingSequence = 1L;
        cameraPriorityDrainFrames = 0L;
    }

    private List<ChunkKey> selectPendingChunkKeys(int selectedCount, RendererFrameState frameState) {
        RendererFrameState effective = frameState == null ? RendererFrameState.unavailable() : frameState;
        if (!effective.valid() || pendingChunks.size() <= selectedCount) {
            return oldestPendingChunkKeys(selectedCount);
        }
        cameraPriorityDrainFrames++;
        LinkedHashSet<ChunkKey> selected = new LinkedHashSet<>(selectedCount);
        addOldestPendingChunkKeys(selected, fairDrainSlots(selectedCount));

        List<PendingChunk<T>> prioritized = new ArrayList<>(pendingChunks.size());
        for (PendingChunk<T> pending : pendingChunks.values()) {
            if (!selected.contains(pending.key())) prioritized.add(pending);
        }
        prioritized.sort(cameraPriorityComparator(effective));
        for (PendingChunk<T> pending : prioritized) {
            if (selected.size() >= selectedCount) break;
            selected.add(pending.key());
        }
        return new ArrayList<>(selected);
    }

    private List<ChunkKey> oldestPendingChunkKeys(int count) {
        LinkedHashSet<ChunkKey> selected = new LinkedHashSet<>(count);
        addOldestPendingChunkKeys(selected, count);
        return new ArrayList<>(selected);
    }

    private void addOldestPendingChunkKeys(Set<ChunkKey> selected, int count) {
        if (count <= 0) return;
        for (PendingChunk<T> pending : pendingChunks.values()) {
            if (selected.size() >= count || selected.size() >= pendingChunks.size()) return;
            selected.add(pending.key());
        }
    }

    private int fairDrainSlots(int selectedCount) {
        if (cameraPriorityDrainFrames % FAIR_DRAIN_INTERVAL != 0L) return 0;
        return selectedCount <= 1 ? selectedCount : Math.max(1, selectedCount / FAIR_QUOTA_DIVISOR);
    }

    private long nextPendingSequence() {
        if (nextPendingSequence == Long.MAX_VALUE) renumberPendingChunks();
        return nextPendingSequence++;
    }

    private void renumberPendingChunks() {
        long sequence = 1L;
        for (var entry : pendingChunks.long2ObjectEntrySet()) {
            PendingChunk<T> pending = entry.getValue();
            entry.setValue(new PendingChunk<>(
                    pending.key(), pending.value(), pending.requiresSourceRefresh(),
                    pending.sourceFlags(), sequence++, pending.queuedNanos()
            ));
        }
        nextPendingSequence = sequence;
    }

    private static <T> Comparator<PendingChunk<T>> cameraPriorityComparator(RendererFrameState frameState) {
        int cameraX = MinecraftSectionCoordinates.chunk(frameState.cameraX());
        int cameraZ = MinecraftSectionCoordinates.chunk(frameState.cameraZ());
        return Comparator
                .comparingLong((PendingChunk<T> pending) ->
                        MinecraftSectionCoordinates.absoluteDifference(pending.key().x(), cameraX)
                                + MinecraftSectionCoordinates.absoluteDifference(pending.key().z(), cameraZ))
                .thenComparingLong(PendingChunk::sequence)
                .thenComparingInt(pending -> pending.key().x())
                .thenComparingInt(pending -> pending.key().z());
    }
}

record PendingChunk<T>(
        ChunkKey key,
        T value,
        boolean requiresSourceRefresh,
        int sourceFlags,
        long sequence,
        long queuedNanos
) {
    PendingChunk {
        if (key == null || value == null) throw new IllegalArgumentException("pending chunk requires key and value");
        if (sequence <= 0L) throw new IllegalArgumentException("sequence must be positive");
        if (sourceFlags == 0) throw new IllegalArgumentException("pending chunk source flags must not be zero");
        if (queuedNanos <= 0L) throw new IllegalArgumentException("pending chunk queuedNanos must be positive");
    }

    String sourceFlagsAsLogFragment() {
        return sourceFlagsAsLogFragment(sourceFlags);
    }

    static String sourceFlagsAsLogFragment(int sourceFlags) {
        return "0x" + Integer.toHexString(sourceFlags);
    }
}
