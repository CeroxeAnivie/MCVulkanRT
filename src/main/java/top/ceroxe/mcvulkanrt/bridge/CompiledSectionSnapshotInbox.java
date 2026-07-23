package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Worker-produced immutable section payloads awaiting render-thread ownership transfer. */
final class CompiledSectionSnapshotInbox {
    /* Dense snapshots are transient handoff payloads, not a second scene DB. */
    static final int DEFAULT_MAX_PENDING_SNAPSHOTS = 128;

    private final ConcurrentHashMap<SectionKey, PendingSnapshot> latest = new ConcurrentHashMap<>();
    private final AtomicLong publicationSequence = new AtomicLong();
    private final int maxPendingSnapshots;

    CompiledSectionSnapshotInbox() {
        this(DEFAULT_MAX_PENDING_SNAPSHOTS);
    }

    CompiledSectionSnapshotInbox(int maxPendingSnapshots) {
        if (maxPendingSnapshots <= 0) {
            throw new IllegalArgumentException("maxPendingSnapshots must be positive");
        }
        this.maxPendingSnapshots = maxPendingSnapshots;
    }

    boolean publish(SectionVoxelSnapshot snapshot, Set<SectionKey> acceptedKeys) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(acceptedKeys, "acceptedKeys");
        if (acceptedKeys.contains(snapshot.key())) {
            latest.put(snapshot.key(), new PendingSnapshot(snapshot, publicationSequence.incrementAndGet()));
            evictOldestOverflow();
            return true;
        }
        return false;
    }

    boolean publish(SectionVoxelSnapshot snapshot, boolean accepted) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!accepted) {
            return false;
        }
        latest.put(snapshot.key(), new PendingSnapshot(snapshot, publicationSequence.incrementAndGet()));
        evictOldestOverflow();
        return true;
    }

    DrainResult drain(Set<SectionKey> acceptedKeys) {
        return drain(acceptedKeys, Integer.MAX_VALUE);
    }

    /**
     * Transfers at most {@code maxAccepted} dense payloads while still retiring stale generations.
     * The inbox is the bounded producer/consumer handoff; draining it wholesale merely moves the
     * unbounded queue one stage downstream and severs source lifetime from CPU build capacity.
     */
    DrainResult drain(Set<SectionKey> acceptedKeys, int maxAccepted) {
        Objects.requireNonNull(acceptedKeys, "acceptedKeys");
        if (maxAccepted < 0) {
            throw new IllegalArgumentException("maxAccepted must not be negative");
        }
        Map<SectionKey, SectionVoxelSnapshot> drained = new LinkedHashMap<>();
        int stalePending = 0;
        int examinedPending = 0;
        /*
         * Publication is already filtered by the active build generation. A
         * generation may still change before the render thread drains, so the
         * accepted-key check remains mandatory. Iterate actual pending work,
         * not the full 32-chunk target on every rendered frame. compare-remove
         * also preserves a newer worker publication racing this drain.
         */
        for (Map.Entry<SectionKey, PendingSnapshot> entry : latest.entrySet()) {
            examinedPending++;
            SectionKey key = entry.getKey();
            PendingSnapshot pending = entry.getValue();
            if (acceptedKeys.contains(key)) {
                if (drained.size() < maxAccepted && latest.remove(key, pending)) {
                    drained.put(key, pending.snapshot());
                }
            } else if (latest.remove(key, pending)) {
                stalePending++;
            }
        }
        int pendingAfter = latest.size();
        return new DrainResult(Map.copyOf(drained), examinedPending, stalePending, pendingAfter);
    }

    int pendingSnapshots() {
        return latest.size();
    }

    /**
     * Read-only generation-agnostic probe used to explain a render-thread
     * fallback.  Callers must still validate ownership with {@link #drain(Set)};
     * an inbox hit only proves that a worker payload exists, not that its ticket
     * is still current.
     */
    boolean hasPendingSnapshot(SectionKey key) {
        return latest.containsKey(Objects.requireNonNull(key, "key"));
    }

    void clear() {
        latest.clear();
    }

    /** Removes dense payloads for cache-retired chunk columns before re-entry can reuse them. */
    int discardChunks(Set<top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey> chunkKeys) {
        Objects.requireNonNull(chunkKeys, "chunkKeys");
        if (chunkKeys.isEmpty() || latest.isEmpty()) {
            return 0;
        }
        int before = latest.size();
        latest.entrySet().removeIf(entry -> chunkKeys.contains(entry.getKey().chunkKey()));
        return before - latest.size();
    }

    private synchronized void evictOldestOverflow() {
        while (latest.size() > maxPendingSnapshots) {
            Map.Entry<SectionKey, PendingSnapshot> oldest = null;
            for (Map.Entry<SectionKey, PendingSnapshot> candidate : latest.entrySet()) {
                if (oldest == null || candidate.getValue().sequence() < oldest.getValue().sequence()) {
                    oldest = candidate;
                }
            }
            if (oldest == null) {
                return;
            }
            latest.remove(oldest.getKey(), oldest.getValue());
        }
    }

    private record PendingSnapshot(SectionVoxelSnapshot snapshot, long sequence) {
        private PendingSnapshot {
            Objects.requireNonNull(snapshot, "snapshot");
            if (sequence <= 0L) {
                throw new IllegalArgumentException("sequence must be positive");
            }
        }
    }

    /** Result of one render-thread transfer pass, including retained old-generation work. */
    record DrainResult(
            Map<SectionKey, SectionVoxelSnapshot> accepted,
            int examinedPending,
            int stalePending,
            int pendingAfter
    ) {
        DrainResult {
            accepted = Map.copyOf(Objects.requireNonNull(accepted, "accepted"));
            if (examinedPending < 0 || stalePending < 0 || pendingAfter < 0) {
                throw new IllegalArgumentException("inbox drain counts must not be negative");
            }
        }
    }
}
