package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;

/** Coalescing section-dirty queue with exact mutation-generation ownership. */
final class PendingSectionRefreshes<T> {
    private static final int FAIR_DRAIN_INTERVAL = 8;
    private static final int FAIR_QUOTA_DIVISOR = 8;
    static final int SUPPORTED_SOURCE_FLAGS = SceneUpdateBatch.SOURCE_RENDER_DIRTY
            | SceneUpdateBatch.SOURCE_BLOCK_MUTATION
            | SceneUpdateBatch.SOURCE_CHUNK_STREAMING;

    private final LinkedHashMap<SectionKey, PendingSectionRefresh<T>> pendingSections = new LinkedHashMap<>();
    private Set<SectionKey> cachedKeySnapshot = Set.of();
    private boolean keySnapshotDirty;
    private long nextPendingSequence = 1L;
    private long nextMutationGeneration = 1L;
    private long cameraPriorityDrainFrames;

    synchronized PendingSectionRefresh<T> enqueue(SectionKey key, T value, int sectionY, int sourceFlags) {
        if (key == null || value == null) {
            throw new IllegalArgumentException("pending section refresh requires key and value");
        }
        if ((sourceFlags & SUPPORTED_SOURCE_FLAGS) == 0) {
            throw new IllegalArgumentException("pending section refresh requires a supported dirty source");
        }
        PendingSectionRefresh<T> previous = pendingSections.get(key);
        long sequence = previous == null ? nextPendingSequence() : previous.sequence();
        int mergedSourceFlags = sourceFlags | (previous == null ? 0 : previous.sourceFlags());
        long mutationGeneration = (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0
                ? nextMutationGeneration()
                : previous == null ? 0L : previous.mutationGeneration();
        PendingSectionRefresh<T> next = new PendingSectionRefresh<>(
                key, value, sectionY, mergedSourceFlags, sequence, mutationGeneration
        );
        pendingSections.put(key, next);
        keySnapshotDirty |= previous == null;
        return next;
    }

    synchronized List<PendingSectionRefresh<T>> peek(int maxSections, RendererFrameState frameState) {
        if (maxSections < 0) throw new IllegalArgumentException("maxSections must not be negative");
        int selectedCount = Math.min(maxSections, pendingSections.size());
        if (selectedCount <= 0) return List.of();
        List<PendingSectionRefresh<T>> selected = new ArrayList<>(selectedCount);
        for (SectionKey key : selectPendingSectionKeys(selectedCount, frameState)) {
            PendingSectionRefresh<T> pending = pendingSections.get(key);
            if (pending != null) selected.add(pending);
        }
        return List.copyOf(selected);
    }

    synchronized List<PendingSectionRefresh<T>> drain(int maxSections, RendererFrameState frameState) {
        if (maxSections < 0) throw new IllegalArgumentException("maxSections must not be negative");
        int selectedCount = Math.min(maxSections, pendingSections.size());
        if (selectedCount <= 0) return List.of();
        List<PendingSectionRefresh<T>> selected = new ArrayList<>(selectedCount);
        for (SectionKey key : selectPendingSectionKeys(selectedCount, frameState)) {
            PendingSectionRefresh<T> pending = pendingSections.remove(key);
            if (pending != null) selected.add(pending);
        }
        keySnapshotDirty |= !selected.isEmpty();
        return selected;
    }

    synchronized PendingSectionRefresh<T> drainOne(RendererFrameState frameState) {
        List<PendingSectionRefresh<T>> selected = drain(1, frameState);
        return selected.isEmpty() ? null : selected.get(0);
    }

    synchronized int pendingSections() {
        return pendingSections.size();
    }

    synchronized Set<SectionKey> snapshotKeys() {
        if (keySnapshotDirty) {
            cachedKeySnapshot = Set.of(pendingSections.keySet().toArray(SectionKey[]::new));
            keySnapshotDirty = false;
        }
        return cachedKeySnapshot;
    }

    synchronized int sourceFlagsFor(SectionKey key) {
        PendingSectionRefresh<T> pending = pendingSections.get(key);
        return pending == null ? 0 : pending.sourceFlags();
    }

    synchronized long mutationGenerationFor(SectionKey key) {
        PendingSectionRefresh<T> pending = pendingSections.get(key);
        return pending == null ? 0L : pending.mutationGeneration();
    }

    synchronized Map<SectionKey, Long> snapshotMutationGenerations() {
        if (pendingSections.isEmpty()) return Map.of();
        LinkedHashMap<SectionKey, Long> generations = new LinkedHashMap<>();
        for (PendingSectionRefresh<T> pending : pendingSections.values()) {
            if (pending.mutationGeneration() > 0L) generations.put(pending.key(), pending.mutationGeneration());
        }
        return generations.isEmpty() ? Map.of() : Map.copyOf(generations);
    }

    synchronized boolean removeMutationCoveredBy(SectionKey key, long admittedMutationGeneration) {
        if (key == null || admittedMutationGeneration <= 0L) return false;
        PendingSectionRefresh<T> pending = pendingSections.get(key);
        if (pending == null
                || pending.mutationGeneration() <= 0L
                || pending.mutationGeneration() > admittedMutationGeneration) {
            return false;
        }
        pendingSections.remove(key);
        keySnapshotDirty = true;
        return true;
    }

    synchronized void restoreMutationGeneration(
            SectionKey key,
            T value,
            int sectionY,
            int sourceFlags,
            long mutationGeneration
    ) {
        if (key == null || value == null || mutationGeneration <= 0L
                || (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) == 0) {
            throw new IllegalArgumentException("restored mutation source requires an exact positive generation");
        }
        PendingSectionRefresh<T> previous = pendingSections.get(key);
        if (previous != null && previous.mutationGeneration() > mutationGeneration) return;
        long sequence = previous == null ? nextPendingSequence() : previous.sequence();
        int mergedFlags = sourceFlags | (previous == null ? 0 : previous.sourceFlags());
        pendingSections.put(
                key,
                new PendingSectionRefresh<>(key, value, sectionY, mergedFlags, sequence, mutationGeneration)
        );
        keySnapshotDirty |= previous == null;
    }

    synchronized PendingSectionRefresh<T> remove(SectionKey key) {
        PendingSectionRefresh<T> removed = pendingSections.remove(key);
        keySnapshotDirty |= removed != null;
        return removed;
    }

    /** Retires producer facts whose backing client-cache column no longer exists. */
    synchronized int discardChunks(Set<top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey> chunkKeys) {
        Objects.requireNonNull(chunkKeys, "chunkKeys");
        if (chunkKeys.isEmpty() || pendingSections.isEmpty()) {
            return 0;
        }
        int before = pendingSections.size();
        pendingSections.entrySet().removeIf(entry -> chunkKeys.contains(entry.getKey().chunkKey()));
        int discarded = before - pendingSections.size();
        keySnapshotDirty |= discarded != 0;
        return discarded;
    }

    synchronized boolean hasPending() {
        return !pendingSections.isEmpty();
    }

    synchronized void clear() {
        pendingSections.clear();
        cachedKeySnapshot = Set.of();
        keySnapshotDirty = false;
        nextPendingSequence = 1L;
        nextMutationGeneration = 1L;
        cameraPriorityDrainFrames = 0L;
    }

    private List<SectionKey> selectPendingSectionKeys(int selectedCount, RendererFrameState frameState) {
        RendererFrameState effective = frameState == null ? RendererFrameState.unavailable() : frameState;
        if (!effective.valid() || pendingSections.size() <= selectedCount) {
            return oldestPendingSectionKeys(selectedCount);
        }
        cameraPriorityDrainFrames++;
        LinkedHashSet<SectionKey> selected = new LinkedHashSet<>(selectedCount);
        addOldestPendingSectionKeys(selected, fairDrainSlots(selectedCount));
        addNearestPendingSectionKeys(selected, selectedCount, effective);
        return new ArrayList<>(selected);
    }

    /** Retains only the bounded best K entries, avoiding a full-backlog sort on interactive drains. */
    private void addNearestPendingSectionKeys(
            LinkedHashSet<SectionKey> selected,
            int selectedCount,
            RendererFrameState frameState
    ) {
        int boundedSlots = Math.min(selectedCount - selected.size(), pendingSections.size() - selected.size());
        if (boundedSlots <= 0) return;
        SectionPriorityComparator<T> priority = new SectionPriorityComparator<>(
                MinecraftSectionCoordinates.chunk(frameState.cameraX()),
                MinecraftSectionCoordinates.chunk(frameState.cameraZ()),
                MinecraftSectionCoordinates.section(frameState.cameraY())
        );
        PriorityQueue<Map.Entry<SectionKey, PendingSectionRefresh<T>>> nearest =
                new PriorityQueue<>(boundedSlots, priority.reversed());
        for (Map.Entry<SectionKey, PendingSectionRefresh<T>> candidate : pendingSections.entrySet()) {
            if (selected.contains(candidate.getKey())) continue;
            if (nearest.size() < boundedSlots) {
                nearest.add(candidate);
            } else if (priority.compare(candidate, nearest.peek()) < 0) {
                nearest.poll();
                nearest.add(candidate);
            }
        }
        ArrayList<Map.Entry<SectionKey, PendingSectionRefresh<T>>> ordered = new ArrayList<>(nearest);
        ordered.sort(priority);
        for (Map.Entry<SectionKey, PendingSectionRefresh<T>> entry : ordered) selected.add(entry.getKey());
    }

    private List<SectionKey> oldestPendingSectionKeys(int count) {
        LinkedHashSet<SectionKey> selected = new LinkedHashSet<>(count);
        addOldestPendingSectionKeys(selected, count);
        return new ArrayList<>(selected);
    }

    private void addOldestPendingSectionKeys(Set<SectionKey> selected, int count) {
        if (count <= 0) return;
        for (SectionKey key : pendingSections.keySet()) {
            if (selected.size() >= count || selected.size() >= pendingSections.size()) return;
            selected.add(key);
        }
    }

    private int fairDrainSlots(int selectedCount) {
        if (cameraPriorityDrainFrames % FAIR_DRAIN_INTERVAL != 0L) return 0;
        return selectedCount <= 1 ? selectedCount : Math.max(1, selectedCount / FAIR_QUOTA_DIVISOR);
    }

    private long nextPendingSequence() {
        if (nextPendingSequence == Long.MAX_VALUE) renumberPendingSections();
        return nextPendingSequence++;
    }

    private long nextMutationGeneration() {
        if (nextMutationGeneration == Long.MAX_VALUE) {
            throw new IllegalStateException("section mutation generation space exhausted");
        }
        return nextMutationGeneration++;
    }

    private void renumberPendingSections() {
        long sequence = 1L;
        for (Map.Entry<SectionKey, PendingSectionRefresh<T>> entry : pendingSections.entrySet()) {
            PendingSectionRefresh<T> pending = entry.getValue();
            entry.setValue(new PendingSectionRefresh<>(
                    pending.key(), pending.value(), pending.sectionY(), pending.sourceFlags(),
                    sequence++, pending.mutationGeneration()
            ));
        }
        nextPendingSequence = sequence;
    }

    private static final class SectionPriorityComparator<T>
            implements Comparator<Map.Entry<SectionKey, PendingSectionRefresh<T>>> {
        private final int cameraChunkX;
        private final int cameraChunkZ;
        private final int cameraSectionY;

        private SectionPriorityComparator(int cameraChunkX, int cameraChunkZ, int cameraSectionY) {
            this.cameraChunkX = cameraChunkX;
            this.cameraChunkZ = cameraChunkZ;
            this.cameraSectionY = cameraSectionY;
        }

        @Override
        public int compare(
                Map.Entry<SectionKey, PendingSectionRefresh<T>> left,
                Map.Entry<SectionKey, PendingSectionRefresh<T>> right
        ) {
            int comparison = Long.compare(distance(left.getKey()), distance(right.getKey()));
            if (comparison != 0) return comparison;
            comparison = Long.compare(left.getValue().sequence(), right.getValue().sequence());
            if (comparison != 0) return comparison;
            comparison = Integer.compare(left.getKey().x(), right.getKey().x());
            if (comparison != 0) return comparison;
            comparison = Integer.compare(left.getKey().y(), right.getKey().y());
            return comparison != 0 ? comparison : Integer.compare(left.getKey().z(), right.getKey().z());
        }

        private long distance(SectionKey key) {
            return MinecraftSectionCoordinates.absoluteDifference(key.x(), cameraChunkX)
                    + MinecraftSectionCoordinates.absoluteDifference(key.y(), cameraSectionY)
                    + MinecraftSectionCoordinates.absoluteDifference(key.z(), cameraChunkZ);
        }
    }
}

record PendingSectionRefresh<T>(
        SectionKey key,
        T value,
        int sectionY,
        int sourceFlags,
        long sequence,
        long mutationGeneration
) {
    PendingSectionRefresh {
        if (key == null || value == null) {
            throw new IllegalArgumentException("pending section refresh requires key and value");
        }
        if (sectionY != key.y()) {
            throw new IllegalArgumentException("pending section refresh sectionY must match key");
        }
        if ((sourceFlags & PendingSectionRefreshes.SUPPORTED_SOURCE_FLAGS) == 0) {
            throw new IllegalArgumentException("pending section refresh requires a supported dirty source");
        }
        if (sequence <= 0L) throw new IllegalArgumentException("sequence must be positive");
        boolean mutationSource = (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
        if (mutationSource != (mutationGeneration > 0L)) {
            throw new IllegalArgumentException(
                    "pending block-mutation flags and mutation generation must be published together"
            );
        }
    }
}
