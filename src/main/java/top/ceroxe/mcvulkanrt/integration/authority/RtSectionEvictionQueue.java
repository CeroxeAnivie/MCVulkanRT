package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneResidencyLimits;

/**
 * Bounded primitive-indexed owner for Section eviction and replacement handoff debt.
 *
 * <p>The policy decides <em>which</em> Section should move. This owner only preserves exact
 * generation identity and fair FIFO polling until the Provider and compiler retirement chain
 * closes. Separating those responsibilities prevents camera heuristics from mutating lifecycle
 * bookkeeping directly.</p>
 */
final class RtSectionEvictionQueue {
    private final Long2ObjectOpenHashMap<PendingEviction> pendingBySection =
            new Long2ObjectOpenHashMap<>(RtSceneResidencyLimits.MAX_CONCURRENT_EVICTIONS * 2);
    private final LongArrayFIFOQueue pendingOrder =
            new LongArrayFIFOQueue(RtSceneResidencyLimits.MAX_CONCURRENT_EVICTIONS);
    private final Long2ObjectOpenHashMap<HeldCandidate> heldBySection =
            new Long2ObjectOpenHashMap<>(RtSceneResidencyLimits.MAX_CONCURRENT_EVICTIONS * 2);
    private final LongArrayFIFOQueue heldOrder =
            new LongArrayFIFOQueue(RtSceneResidencyLimits.MAX_CONCURRENT_EVICTIONS);

    boolean full() {
        return pendingBySection.size() >= RtSceneResidencyLimits.MAX_CONCURRENT_EVICTIONS
                || heldBySection.size() >= RtSceneResidencyLimits.MAX_CONCURRENT_EVICTIONS;
    }

    boolean contains(long sectionKey) {
        return pendingBySection.containsKey(sectionKey) || heldBySection.containsKey(sectionKey);
    }

    boolean matchesPending(long sectionKey, long levelEpoch, long generation) {
        PendingEviction pending = pendingBySection.get(sectionKey);
        return pending != null && pending.levelEpoch == levelEpoch
                && pending.recordGeneration == generation;
    }

    boolean matchesHeld(long sectionKey, long levelEpoch, long generation) {
        HeldCandidate candidate = heldBySection.get(sectionKey);
        return candidate != null && candidate.levelEpoch == levelEpoch
                && candidate.recordGeneration == generation;
    }

    HeldCandidate pollHeld() {
        while (!heldOrder.isEmpty()) {
            HeldCandidate candidate = heldBySection.remove(heldOrder.dequeueLong());
            if (candidate != null) return candidate;
        }
        return null;
    }

    boolean begin(RtSectionResidencyLedger.Entry entry, boolean replacement) {
        if (entry == null || entry.evicting
                || pendingBySection.size() >= RtSceneResidencyLimits.MAX_CONCURRENT_EVICTIONS
                || pendingBySection.containsKey(entry.sectionKey)) return false;
        entry.evicting = true;
        PendingEviction pending = new PendingEviction(
                entry.sectionKey, entry.levelEpoch, entry.recordGeneration,
                entry.ids.meshId(), entry.bytes, replacement
        );
        pendingBySection.put(entry.sectionKey, pending);
        pendingOrder.enqueue(entry.sectionKey);
        return true;
    }

    boolean beginSwap(
            RtSectionResidencyLedger.Entry entry,
            long candidateSectionKey,
            long candidateLevelEpoch,
            long candidateGeneration
    ) {
        if (entry == null || entry.evicting || full()
                || pendingBySection.containsKey(entry.sectionKey)
                || contains(candidateSectionKey)) return false;
        entry.evicting = true;
        PendingEviction pending = new PendingEviction(
                entry.sectionKey, entry.levelEpoch, entry.recordGeneration,
                entry.ids.meshId(), entry.bytes, true
        );
        pendingBySection.put(entry.sectionKey, pending);
        pendingOrder.enqueue(entry.sectionKey);
        heldBySection.put(candidateSectionKey, new HeldCandidate(
                candidateSectionKey, candidateLevelEpoch, candidateGeneration
        ));
        heldOrder.enqueue(candidateSectionKey);
        return true;
    }

    int retirementPolls() {
        return Math.min(
                RtSceneResidencyLimits.MAX_RETIREMENT_POLLS_PER_MAINTENANCE,
                pendingOrder.size()
        );
    }

    PendingEviction pollPending() {
        while (!pendingOrder.isEmpty()) {
            PendingEviction pending = pendingBySection.get(pendingOrder.dequeueLong());
            if (pending != null) return pending;
        }
        return null;
    }

    void requeue(PendingEviction pending) {
        if (pendingBySection.get(pending.sectionKey) == pending) {
            pendingOrder.enqueue(pending.sectionKey);
        }
    }

    void complete(PendingEviction pending) {
        if (!pendingBySection.remove(pending.sectionKey, pending)) {
            throw new IllegalStateException("completed eviction is not the exact queued owner");
        }
    }

    PendingEviction pending(long sectionKey) {
        return pendingBySection.get(sectionKey);
    }

    Iterable<PendingEviction> pendingEntries() {
        return pendingBySection.values();
    }

    int pendingSize() {
        return pendingBySection.size();
    }

    int heldSize() {
        return heldBySection.size();
    }

    boolean isPendingEmpty() {
        return pendingBySection.isEmpty();
    }

    void clear() {
        pendingBySection.clear();
        pendingOrder.clear();
        heldBySection.clear();
        heldOrder.clear();
    }

    static final class PendingEviction {
        final long sectionKey;
        final long levelEpoch;
        final long recordGeneration;
        final long meshId;
        final long bytes;
        final boolean replacement;
        boolean accepted;

        private PendingEviction(
                long sectionKey,
                long levelEpoch,
                long recordGeneration,
                long meshId,
                long bytes,
                boolean replacement
        ) {
            this.sectionKey = sectionKey;
            this.levelEpoch = levelEpoch;
            this.recordGeneration = recordGeneration;
            this.meshId = meshId;
            this.bytes = bytes;
            this.replacement = replacement;
        }

        boolean matches(long sectionKey, long levelEpoch, long generation, long meshId) {
            return this.sectionKey == sectionKey && this.levelEpoch == levelEpoch
                    && this.recordGeneration == generation && this.meshId == meshId;
        }
    }

    record HeldCandidate(long sectionKey, long levelEpoch, long recordGeneration) {
    }
}
