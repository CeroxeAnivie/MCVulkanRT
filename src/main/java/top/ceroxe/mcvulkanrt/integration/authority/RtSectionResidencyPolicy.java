package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetIds;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneSectionResidencyObserver;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneResidencyLimits;

import java.util.Objects;

/**
 * Camera-prioritized, generation-safe owner for the bounded loaded-Section RT working set.
 *
 * <p>Eviction never changes G3 membership. It removes only the exact G7/G8 asset identity, after
 * Provider acceptance, while the authority record and all of its revisions remain live. A later
 * admission therefore captures and builds the current generation instead of resurrecting cached
 * geometry.</p>
 */
final class RtSectionResidencyPolicy implements RtSceneSectionResidencyObserver, AutoCloseable {
    private static final long NO_SECTION = Long.MIN_VALUE;

    private final boolean enabled;
    private final RtAuthorityRegistry registry;
    private final RtSectionResidencyLedger ledger = new RtSectionResidencyLedger();
    private final RtSectionEvictionQueue evictions = new RtSectionEvictionQueue();
    private final RtSectionResidencyPriority priority = new RtSectionResidencyPriority();
    private final int softResidentMeshes;
    private final long softRetainedMeshBytes;
    private RetirementRelease retirementRelease;
    private EvictionSafety evictionSafety;

    private boolean saturated;
    private boolean closed;
    private boolean gateFailed;
    private int generalVacancyPermits;
    private int heldVacancyPermits;

    private long evictionRequests;
    private long evictionCompletions;
    private long capacityEvictions;
    private long distanceSwaps;
    private long initialAdmissions;
    private long residentUpdateAdmissions;
    private long replacementAdmissions;
    private long heldCandidateAdmissions;
    private long deferredCandidates;
    private long heldCandidates;
    private long staleHeldCandidates;
    private long readyRequeues;
    private long evictionsCancelledByReset;
    private long heldCandidatesCancelledByReset;
    private long evictionsDiscardedOnClose;
    private long heldCandidatesDiscardedOnClose;

    private RtSectionResidencyPolicy(
            boolean enabled,
            RtAuthorityRegistry registry,
            int softResidentMeshes,
            long softRetainedMeshBytes
    ) {
        this.enabled = enabled;
        this.registry = Objects.requireNonNull(registry, "registry");
        if (softResidentMeshes <= 0
                || softResidentMeshes > RtSceneResidencyLimits.SOFT_RESIDENT_MESHES
                || softRetainedMeshBytes <= 0L
                || softRetainedMeshBytes > RtSceneResidencyLimits.SOFT_RETAINED_MESH_BYTES) {
            throw new IllegalArgumentException("Section residency soft limits are invalid");
        }
        this.softResidentMeshes = softResidentMeshes;
        this.softRetainedMeshBytes = softRetainedMeshBytes;
    }

    static RtSectionResidencyPolicy disabled(RtAuthorityRegistry registry) {
        return new RtSectionResidencyPolicy(
                false, registry, RtSceneResidencyLimits.SOFT_RESIDENT_MESHES,
                RtSceneResidencyLimits.SOFT_RETAINED_MESH_BYTES
        );
    }

    static RtSectionResidencyPolicy enabled(RtAuthorityRegistry registry) {
        return new RtSectionResidencyPolicy(
                true, registry, RtSceneResidencyLimits.SOFT_RESIDENT_MESHES,
                RtSceneResidencyLimits.SOFT_RETAINED_MESH_BYTES
        );
    }

    static RtSectionResidencyPolicy enabledForTest(
            RtAuthorityRegistry registry,
            int softResidentMeshes,
            long softRetainedMeshBytes
    ) {
        return new RtSectionResidencyPolicy(
                true, registry, softResidentMeshes, softRetainedMeshBytes
        );
    }

    void installRetirementRelease(RetirementRelease release) {
        if (retirementRelease != null) {
            throw new IllegalStateException("Section residency retirement release was installed twice");
        }
        retirementRelease = Objects.requireNonNull(release, "release");
    }

    void installEvictionSafety(EvictionSafety safety) {
        if (evictionSafety != null) {
            throw new IllegalStateException("Section residency eviction safety was installed twice");
        }
        evictionSafety = Objects.requireNonNull(safety, "safety");
    }

    boolean enabled() {
        return enabled;
    }

    boolean isPrioritySection(long sectionKey) {
        return enabled && ledger.containsSection(sectionKey);
    }

    void observeCamera(RtFrameEnvironmentSnapshot environment) {
        if (!enabled || closed || environment == null
                || environment.levelEpoch() != registry.levelEpoch()) return;
        priority.observe(environment);
    }

    void observeCameraSection(int x, int y, int z) {
        if (enabled && !closed) priority.observeSection(x, y, z);
    }

    Admission admission(long sectionKey) {
        if (!enabled || closed) return Admission.ADMIT;
        RtSectionContentView view = registry.sectionContentView(sectionKey);
        if (view == null || !view.ready()) return Admission.ADMIT;
        RtSectionResidencyLedger.Entry current = ledger.current(sectionKey);
        if (current != null && current.levelEpoch == view.levelEpoch()
                && current.recordGeneration == view.recordGeneration() && !current.evicting) {
            residentUpdateAdmissions++;
            return Admission.ADMIT;
        }
        if (matchesPending(sectionKey, view.levelEpoch(), view.recordGeneration())
                || matchesHeld(sectionKey, view.levelEpoch(), view.recordGeneration())) {
            deferredCandidates++;
            return Admission.DEFER;
        }
        if (evictions.contains(sectionKey)) {
            deferredCandidates++;
            return Admission.DEFER;
        }
        if (!priority.ready()) {
            deferredCandidates++;
            return Admission.DEFER;
        }
        updateSaturation();
        if (!saturated && belowSoftLimits()) {
            initialAdmissions++;
            return Admission.ADMIT;
        }
        if (generalVacancyPermits != 0 && belowSoftLimits()) {
            generalVacancyPermits--;
            replacementAdmissions++;
            return Admission.ADMIT;
        }
        if (evictions.full()) {
            deferredCandidates++;
            return Admission.DEFER;
        }
        RtSectionResidencyLedger.Entry farthest = farthestEvictable();
        if (farthest != null && priority.sufficientlyCloser(sectionKey, farthest.sectionKey)) {
            if (!evictions.beginSwap(
                    farthest, sectionKey, view.levelEpoch(), view.recordGeneration()
            )) {
                gateFailed = true;
                return Admission.DEFER;
            }
            heldCandidates++;
            evictionRequests++;
            distanceSwaps++;
            return Admission.HOLD;
        }
        deferredCandidates++;
        return Admission.DEFER;
    }

    long pollHeldCandidate() {
        if (!enabled || closed || heldVacancyPermits == 0 || !belowSoftLimits()) {
            return NO_SECTION;
        }
        while (true) {
            RtSectionEvictionQueue.HeldCandidate candidate = evictions.pollHeld();
            if (candidate == null) {
                transferOrphanedHeldVacancies();
                return NO_SECTION;
            }
            if (!registry.matchesActiveSectionGeneration(
                    candidate.sectionKey(), candidate.levelEpoch(), candidate.recordGeneration())) {
                staleHeldCandidates++;
                continue;
            }
            heldVacancyPermits--;
            replacementAdmissions++;
            heldCandidateAdmissions++;
            return candidate.sectionKey();
        }
    }

    void maintain() {
        if (!enabled || closed || retirementRelease == null) return;
        int polls = evictions.retirementPolls();
        for (int index = 0; index < polls; index++) {
            RtSectionEvictionQueue.PendingEviction pending = evictions.pollPending();
            if (pending == null) break;
            if (retirementRelease.release(
                    pending.sectionKey, pending.levelEpoch, pending.recordGeneration)) {
                evictions.complete(pending);
                completeEviction(pending);
            } else {
                evictions.requeue(pending);
            }
        }
        updateSaturation();
        scheduleCapacityEvictions();
    }

    boolean discardsResultForPendingEviction(RtAssetBuildResult result) {
        if (!enabled || evictions.isPendingEmpty() || result == null || !result.isOpen()) return false;
        var stamp = result.stamp();
        return matchesPending(stamp.key(), stamp.levelEpoch(), stamp.recordGeneration());
    }

    void recordReadyRequeue() {
        readyRequeues++;
    }

    RtSectionResidencySnapshot snapshot() {
        return new RtSectionResidencySnapshot(
                ledger.size(), ledger.maximumResidentMeshes(), ledger.retainedMeshBytes(),
                ledger.maximumRetainedMeshBytes(), ledger.acceptedResults(),
                ledger.acceptedReplacements(), ledger.acceptedEmptyRemovals(),
                ledger.retirementAcceptances(), evictionRequests,
                evictionCompletions, capacityEvictions, distanceSwaps, initialAdmissions,
                residentUpdateAdmissions, replacementAdmissions, deferredCandidates,
                heldCandidateAdmissions, heldCandidates, staleHeldCandidates,
                priority.changes(), readyRequeues,
                evictionsCancelledByReset, heldCandidatesCancelledByReset,
                evictionsDiscardedOnClose, heldCandidatesDiscardedOnClose,
                generalVacancyPermits, heldVacancyPermits,
                evictions.pendingSize(), evictions.heldSize(), priority.ready(),
                saturated, !evictions.isPendingEmpty(), evictions.heldSize() != 0, closed,
                gateFailed()
        );
    }

    @Override
    public void acceptedResult(RtAssetBuildResult result) {
        if (!enabled || closed || result == null || !result.isOpen()) return;
        boolean wasResident = result.hasAssetIdentity()
                && ledger.current(result.stamp().key()) != null;
        if (result.empty()) {
            ledger.acceptedResult(result);
            if (wasResident) grantGeneralVacancy();
            return;
        }
        ledger.acceptedResult(result);
        updateSaturation();
    }

    @Override
    public void acceptedRetirement(
            long sectionKey,
            long levelEpoch,
            long recordGeneration,
            RtSectionAssetIds ids
    ) {
        if (!enabled || closed || ids == null) return;
        RtSectionResidencyLedger.Entry removed = ledger.acceptedRetirement(ids.meshId());
        RtSectionEvictionQueue.PendingEviction pending = evictions.pending(sectionKey);
        if (pending != null && pending.matches(
                sectionKey, levelEpoch, recordGeneration, ids.meshId())) {
            pending.accepted = true;
        } else if (removed != null) {
            grantGeneralVacancy();
        }
    }

    @Override
    public void acceptedReset() {
        if (!enabled || closed) return;
        evictionsCancelledByReset += evictions.pendingSize();
        heldCandidatesCancelledByReset += evictions.heldSize();
        ledger.clear();
        saturated = false;
        evictions.clear();
        generalVacancyPermits = 0;
        heldVacancyPermits = 0;
    }

    boolean gateFailed() {
        return gateFailed || ledger.gateFailed();
    }

    @Override
    public void close() {
        if (closed) return;
        evictionsDiscardedOnClose += evictions.pendingSize();
        heldCandidatesDiscardedOnClose += evictions.heldSize();
        ledger.clear();
        evictions.clear();
        generalVacancyPermits = 0;
        heldVacancyPermits = 0;
        closed = true;
    }

    private boolean beginEviction(RtSectionResidencyLedger.Entry entry, boolean replacement) {
        if (!evictions.begin(entry, replacement)) return false;
        evictionRequests++;
        if (replacement) distanceSwaps++;
        else capacityEvictions++;
        return true;
    }

    private void completeEviction(RtSectionEvictionQueue.PendingEviction pending) {
        RtSectionResidencyLedger.Entry removed = ledger.remove(pending.meshId);
        if (removed != null && !pending.accepted) {
            // ABSENT can only mean another exact owner (normally G3) completed the same removal.
            ledger.recordExternallyCompletedRetirement();
        }
        evictionCompletions++;
        if (pending.replacement) grantHeldVacancy();
    }

    private void scheduleCapacityEvictions() {
        long projectedBytes = ledger.retainedMeshBytes();
        int projectedMeshes = ledger.size();
        for (RtSectionEvictionQueue.PendingEviction pending : evictions.pendingEntries()) {
            if (!pending.replacement) {
                projectedBytes = Math.max(0L, projectedBytes - pending.bytes);
                projectedMeshes = Math.max(0, projectedMeshes - 1);
            }
        }
        while ((projectedBytes > softRetainedMeshBytes || projectedMeshes > softResidentMeshes)
                && evictions.pendingSize() < RtSceneResidencyLimits.MAX_CONCURRENT_EVICTIONS) {
            RtSectionResidencyLedger.Entry farthest = farthestEvictable();
            if (farthest == null) return;
            if (!beginEviction(farthest, false)) {
                gateFailed = true;
                return;
            }
            projectedBytes = Math.max(0L, projectedBytes - farthest.bytes);
            projectedMeshes = Math.max(0, projectedMeshes - 1);
        }
    }

    private void grantGeneralVacancy() {
        if (!saturated || generalVacancyPermits == Integer.MAX_VALUE) return;
        generalVacancyPermits++;
    }

    private void grantHeldVacancy() {
        if (!saturated || heldVacancyPermits == Integer.MAX_VALUE) return;
        heldVacancyPermits++;
    }

    private void transferOrphanedHeldVacancies() {
        if (evictions.heldSize() != 0 || heldVacancyPermits == 0) return;
        long combined = (long) generalVacancyPermits + heldVacancyPermits;
        if (combined > Integer.MAX_VALUE) {
            generalVacancyPermits = Integer.MAX_VALUE;
            gateFailed = true;
        } else {
            generalVacancyPermits = (int) combined;
        }
        heldVacancyPermits = 0;
    }

    private RtSectionResidencyLedger.Entry farthestEvictable() {
        if (!priority.ready() || evictionSafety == null) return null;
        RtSectionResidencyLedger.Entry farthest = null;
        long farthestDistance = Long.MIN_VALUE;
        for (RtSectionResidencyLedger.Entry entry : ledger.entries()) {
            if (entry.evicting || !registry.matchesActiveSectionGeneration(
                    entry.sectionKey, entry.levelEpoch, entry.recordGeneration)
                    || !evictionSafety.safe(
                    entry.sectionKey, entry.levelEpoch, entry.recordGeneration)) continue;
            long distance = priority.distanceSquared(entry.sectionKey);
            if (distance > farthestDistance
                    || distance == farthestDistance && (farthest == null
                    || Long.compareUnsigned(entry.sectionKey, farthest.sectionKey) > 0)) {
                farthest = entry;
                farthestDistance = distance;
            }
        }
        return farthest;
    }

    private void updateSaturation() {
        if (!saturated && (ledger.retainedMeshBytes() >= softRetainedMeshBytes
                || ledger.size() >= softResidentMeshes)) {
            saturated = true;
        }
    }

    private boolean belowSoftLimits() {
        return ledger.retainedMeshBytes() < softRetainedMeshBytes
                && ledger.size() < softResidentMeshes;
    }

    private boolean matchesPending(long sectionKey, long levelEpoch, long generation) {
        return evictions.matchesPending(sectionKey, levelEpoch, generation);
    }

    private boolean matchesHeld(long sectionKey, long levelEpoch, long generation) {
        return evictions.matchesHeld(sectionKey, levelEpoch, generation);
    }

    enum Admission {
        ADMIT,
        DEFER,
        HOLD
    }

    @FunctionalInterface
    interface RetirementRelease {
        boolean release(long sectionKey, long levelEpoch, long recordGeneration);
    }

    @FunctionalInterface
    interface EvictionSafety {
        boolean safe(long sectionKey, long levelEpoch, long recordGeneration);
    }

}
