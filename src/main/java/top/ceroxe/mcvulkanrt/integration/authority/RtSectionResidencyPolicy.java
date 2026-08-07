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
    private static final int CAMERA_REGION_HORIZONTAL_RADIUS = 1;
    // The smoke and normal creative-flight paths can place the camera well above terrain. The
    // lower bound therefore follows the visible world volume farther than the upper bound, while
    // remaining a fixed 3x3x13 probe independent of render distance.
    private static final int CAMERA_REGION_BELOW_RADIUS = 10;
    private static final int CAMERA_REGION_ABOVE_RADIUS = 2;

    private final boolean enabled;
    private final RtAuthorityRegistry registry;
    private final RtSectionResidencyLedger ledger = new RtSectionResidencyLedger();
    private final RtSectionEvictionQueue evictions = new RtSectionEvictionQueue();
    private final RtSectionResidencyPriority priority = new RtSectionResidencyPriority();
    private final RtCameraRegionCoverageLedger cameraCoverage =
            new RtCameraRegionCoverageLedger();
    private final RtSectionRegionState regionState = new RtSectionRegionState();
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
    private long cameraCandidateSelections;
    private long cameraCandidateInFlightSuppressions;
    private long evictionsCancelledByReset;
    private long heldCandidatesCancelledByReset;
    private long evictionsDiscardedOnClose;
    private long heldCandidatesDiscardedOnClose;
    private int cameraRegionRequiredSections;
    private int cameraRegionReadySections;
    private int cameraRegionResidentSections;
    private int cameraRegionAcceptedEmptySections;
    private int cameraRegionMissingSections;
    private int cameraRegionStaleSections;
    private boolean cameraRegionReady;
    private long cameraRegionFirstStaleSection = NO_SECTION;
    private int cameraRegionFirstStaleMismatchMask;
    private long cameraRegionFirstStaleStateRecordGeneration;
    private long cameraRegionFirstStaleResidentRecordGeneration;
    private long cameraRegionFirstStaleStateChunkGeneration;
    private long cameraRegionFirstStaleResidentChunkGeneration;
    private long cameraRegionFirstStaleStateGeometryRevision;
    private long cameraRegionFirstStaleResidentGeometryRevision;
    private long cameraRegionFirstStaleStateShadingRevision;
    private long cameraRegionFirstStaleResidentShadingRevision;
    private long cameraRegionFirstStaleStateLightRevision;
    private long cameraRegionFirstStaleResidentLightRevision;
    private long cameraRegionFirstStaleStateBiomeRevision;
    private long cameraRegionFirstStaleResidentBiomeRevision;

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

    /**
     * Returns one current-generation, non-empty Section in the bounded camera core that still
     * lacks an accepted residency entry. This is a fixed probe used to prevent a large FIFO ready
     * backlog from starving the correctness boundary; it does not mutate ownership.
     */
    long nextCameraRegionCandidate() {
        if (!enabled || closed || !priority.ready()) return NO_SECTION;
        int centerX = priority.cameraSectionX();
        int centerY = priority.cameraSectionY();
        int centerZ = priority.cameraSectionZ();
        long epoch = registry.levelEpoch();
        for (int dz = -CAMERA_REGION_HORIZONTAL_RADIUS;
                dz <= CAMERA_REGION_HORIZONTAL_RADIUS; dz++) {
            for (int dx = -CAMERA_REGION_HORIZONTAL_RADIUS;
                    dx <= CAMERA_REGION_HORIZONTAL_RADIUS; dx++) {
                for (int dy = -CAMERA_REGION_BELOW_RADIUS;
                        dy <= CAMERA_REGION_ABOVE_RADIUS; dy++) {
                    long key = net.minecraft.core.SectionPos.asLong(
                            centerX + dx, centerY + dy, centerZ + dz);
                    if (!registry.readSectionRegionState(key, epoch, regionState)
                            || !regionState.present || regionState.empty || !regionState.ready) {
                        continue;
                    }
                    RtSectionResidencyLedger.Entry resident = ledger.current(key);
                    if (resident == null || !resident.matches(regionState) || resident.evicting) {
                        if (cameraCoverage.covers(key, regionState)) continue;
                        if (!matchesPending(key, epoch, regionState.recordGeneration)
                                && !matchesHeld(key, epoch, regionState.recordGeneration)
                                && !evictions.contains(key)) {
                            if (evictionSafety != null && !evictionSafety.safe(
                                    key, epoch, regionState.recordGeneration)) {
                                cameraCandidateInFlightSuppressions++;
                                continue;
                            }
                            cameraCandidateSelections++;
                            return key;
                        }
                    }
                }
            }
        }
        return NO_SECTION;
    }

    void observeCamera(RtFrameEnvironmentSnapshot environment) {
        if (!enabled || closed || environment == null
                || environment.levelEpoch() != registry.levelEpoch()) return;
        long changes = priority.changes();
        priority.observe(environment);
        if (priority.changes() != changes) pruneCameraCoverage();
    }

    void observeCameraSection(int x, int y, int z) {
        if (!enabled || closed) return;
        long changes = priority.changes();
        priority.observeSection(x, y, z);
        if (priority.changes() != changes) pruneCameraCoverage();
    }

    Admission admission(long sectionKey) {
        if (!enabled || closed) return Admission.ADMIT;
        RtSectionContentView view = registry.sectionContentView(sectionKey);
        if (view == null || !view.ready()) return Admission.ADMIT;
        RtSectionResidencyLedger.Entry current = ledger.current(sectionKey);
        if (current != null && current.matches(view) && !current.evicting) {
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
        // The bounded cutover core is a correctness reservation, not merely a distance hint. A
        // required Section at the lower/upper camera boundary can legitimately be farther than
        // the current working-set tail; applying ordinary hysteresis here would defer it forever
        // once the set is saturated. Retire only a non-core entry for this exceptional admission,
        // preserving already resident core Sections and the exact G7/G8 ownership protocol.
        boolean cameraRegionRequired = isCameraRegionRequired(sectionKey, view.levelEpoch());
        RtSectionResidencyLedger.Entry farthest = farthestEvictable(cameraRegionRequired);
        if (farthest != null && (cameraRegionRequired
                || priority.sufficientlyCloser(sectionKey, farthest.sectionKey))) {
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
        refreshCameraRegionEvidence();
        return new RtSectionResidencySnapshot(
                ledger.size(), ledger.maximumResidentMeshes(), ledger.retainedMeshBytes(),
                ledger.maximumRetainedMeshBytes(), ledger.acceptedResults(),
                ledger.acceptedReplacements(), ledger.acceptedEmptyRemovals(),
                ledger.retirementAcceptances(), evictionRequests,
                evictionCompletions, capacityEvictions, distanceSwaps, initialAdmissions,
                residentUpdateAdmissions, replacementAdmissions, deferredCandidates,
                heldCandidateAdmissions, heldCandidates, staleHeldCandidates,
                priority.changes(), readyRequeues,
                cameraCandidateSelections, cameraCandidateInFlightSuppressions,
                cameraCoverage.acceptances(), cameraCoverage.invalidations(), cameraCoverage.size(),
                evictionsCancelledByReset, heldCandidatesCancelledByReset,
                evictionsDiscardedOnClose, heldCandidatesDiscardedOnClose,
                generalVacancyPermits, heldVacancyPermits,
                evictions.pendingSize(), evictions.heldSize(), priority.ready(),
                saturated, !evictions.isPendingEmpty(), evictions.heldSize() != 0, closed,
                gateFailed(), cameraRegionRequiredSections, cameraRegionReadySections,
                cameraRegionResidentSections, cameraRegionAcceptedEmptySections,
                cameraRegionMissingSections,
                cameraRegionStaleSections, cameraRegionReady,
                cameraRegionFirstStaleSection, cameraRegionFirstStaleMismatchMask,
                cameraRegionFirstStaleStateRecordGeneration,
                cameraRegionFirstStaleResidentRecordGeneration,
                cameraRegionFirstStaleStateChunkGeneration,
                cameraRegionFirstStaleResidentChunkGeneration,
                cameraRegionFirstStaleStateGeometryRevision,
                cameraRegionFirstStaleResidentGeometryRevision,
                cameraRegionFirstStaleStateShadingRevision,
                cameraRegionFirstStaleResidentShadingRevision,
                cameraRegionFirstStaleStateLightRevision,
                cameraRegionFirstStaleResidentLightRevision,
                cameraRegionFirstStaleStateBiomeRevision,
                cameraRegionFirstStaleResidentBiomeRevision
        );
    }

    @Override
    public void acceptedResult(RtAssetBuildResult result) {
        if (!enabled || closed || result == null || !result.isOpen()) return;
        boolean wasResident = result.hasAssetIdentity()
                && ledger.current(result.stamp().key()) != null;
        if (result.empty()) {
            var stamp = result.stamp();
            if (registry.matchesActiveSectionGeneration(
                    stamp.key(), stamp.levelEpoch(), stamp.recordGeneration())
                    && isCameraRegionRequired(stamp.key(), stamp.levelEpoch())) {
                cameraCoverage.acceptedEmpty(stamp);
            }
            ledger.acceptedResult(result);
            if (wasResident) grantGeneralVacancy();
            return;
        }
        cameraCoverage.acceptedMesh(result.stamp().key());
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
        cameraCoverage.clear();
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
        cameraCoverage.clear();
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
        return farthestEvictable(false);
    }

    private RtSectionResidencyLedger.Entry farthestEvictable(boolean protectCameraRegion) {
        if (!priority.ready() || evictionSafety == null) return null;
        RtSectionResidencyLedger.Entry farthest = null;
        long farthestDistance = Long.MIN_VALUE;
        for (RtSectionResidencyLedger.Entry entry : ledger.entries()) {
            // An accepted asset from an older G3 generation is precisely the retirement debt
            // that must be reclaimed when content changes faster than G8 can apply it. Skipping
            // stale entries here makes every retained slot unevictable and permanently starves
            // a current camera Section. The retirement callback below still carries the exact
            // epoch/generation and therefore rejects ABA; only in-flight ownership can defer it.
            if (entry.evicting || protectCameraRegion
                    && isCurrentCameraRegionResidency(entry)) continue;
            long distance = priority.distanceSquared(entry.sectionKey);
            boolean farther = distance > farthestDistance
                    || distance == farthestDistance && (farthest == null
                    || Long.compareUnsigned(entry.sectionKey, farthest.sectionKey) > 0);
            // The safety predicate inspects bounded compiler/G8 ownership. Once a safe farther
            // entry exists, evaluating it for closer entries cannot affect the selected result.
            if (!farther || !evictionSafety.safe(
                    entry.sectionKey, entry.levelEpoch, entry.recordGeneration)) continue;
            farthest = entry;
            farthestDistance = distance;
        }
        return farthest;
    }

    private boolean isCurrentCameraRegionResidency(RtSectionResidencyLedger.Entry entry) {
        return isCameraRegionRequired(entry.sectionKey, entry.levelEpoch)
                && entry.matches(regionState);
    }

    private boolean isCameraRegionRequired(long sectionKey, long expectedLevelEpoch) {
        if (!priority.ready() || expectedLevelEpoch != registry.levelEpoch()) return false;
        int centerX = priority.cameraSectionX();
        int centerY = priority.cameraSectionY();
        int centerZ = priority.cameraSectionZ();
        for (int dz = -CAMERA_REGION_HORIZONTAL_RADIUS;
                dz <= CAMERA_REGION_HORIZONTAL_RADIUS; dz++) {
            for (int dx = -CAMERA_REGION_HORIZONTAL_RADIUS;
                    dx <= CAMERA_REGION_HORIZONTAL_RADIUS; dx++) {
                for (int dy = -CAMERA_REGION_BELOW_RADIUS;
                        dy <= CAMERA_REGION_ABOVE_RADIUS; dy++) {
                    long candidate = net.minecraft.core.SectionPos.asLong(
                            centerX + dx, centerY + dy, centerZ + dz);
                    if (candidate != sectionKey) continue;
                    if (!registry.readSectionRegionState(candidate, expectedLevelEpoch, regionState)) {
                        return false;
                    }
                    return regionState.present && !regionState.empty && regionState.ready
                            && regionState.levelEpoch == expectedLevelEpoch;
                }
            }
        }
        return false;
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

    /**
     * Proves only a bounded cutover core. Remote ready hints remain observable and continue to
     * drain after cutover, while a missing or stale Section in the visible core keeps G12 closed.
     */
    private void refreshCameraRegionEvidence() {
        cameraRegionRequiredSections = 0;
        cameraRegionReadySections = 0;
        cameraRegionResidentSections = 0;
        cameraRegionAcceptedEmptySections = 0;
        cameraRegionMissingSections = 0;
        cameraRegionStaleSections = 0;
        cameraRegionReady = false;
        cameraRegionFirstStaleSection = NO_SECTION;
        cameraRegionFirstStaleMismatchMask = 0;
        cameraRegionFirstStaleStateRecordGeneration = 0L;
        cameraRegionFirstStaleResidentRecordGeneration = 0L;
        cameraRegionFirstStaleStateChunkGeneration = 0L;
        cameraRegionFirstStaleResidentChunkGeneration = 0L;
        cameraRegionFirstStaleStateGeometryRevision = 0L;
        cameraRegionFirstStaleResidentGeometryRevision = 0L;
        cameraRegionFirstStaleStateShadingRevision = 0L;
        cameraRegionFirstStaleResidentShadingRevision = 0L;
        cameraRegionFirstStaleStateLightRevision = 0L;
        cameraRegionFirstStaleResidentLightRevision = 0L;
        cameraRegionFirstStaleStateBiomeRevision = 0L;
        cameraRegionFirstStaleResidentBiomeRevision = 0L;
        if (!enabled || closed || !priority.ready()) return;

        int centerX = priority.cameraSectionX();
        int centerY = priority.cameraSectionY();
        int centerZ = priority.cameraSectionZ();
        long epoch = registry.levelEpoch();
        boolean centerPlaneComplete = true;
        for (int dz = -CAMERA_REGION_HORIZONTAL_RADIUS;
                dz <= CAMERA_REGION_HORIZONTAL_RADIUS; dz++) {
            for (int dx = -CAMERA_REGION_HORIZONTAL_RADIUS;
                    dx <= CAMERA_REGION_HORIZONTAL_RADIUS; dx++) {
                long centerKey = net.minecraft.core.SectionPos.asLong(centerX + dx, centerY, centerZ + dz);
                if (!registry.readSectionRegionState(centerKey, epoch, regionState)) {
                    centerPlaneComplete = false;
                }
                for (int dy = -CAMERA_REGION_BELOW_RADIUS;
                        dy <= CAMERA_REGION_ABOVE_RADIUS; dy++) {
                    if (dy != 0) {
                        long key = net.minecraft.core.SectionPos.asLong(
                                centerX + dx, centerY + dy, centerZ + dz);
                        if (!registry.readSectionRegionState(key, epoch, regionState)) continue;
                        evaluateRegionSection(regionState, key, epoch);
                    } else if (regionState.present) {
                        evaluateRegionSection(regionState, centerKey, epoch);
                    }
                }
            }
        }
        if (!centerPlaneComplete || cameraRegionRequiredSections == 0) {
            // A complete all-air probe cannot prove that the RT world has a visible geometry
            // owner. Keep this distinct from stale ownership so the HUD/log explains the hold.
            cameraRegionMissingSections++;
        }
        cameraRegionReady = centerPlaneComplete
                && cameraRegionMissingSections == 0
                && cameraRegionStaleSections == 0
                && cameraRegionRequiredSections > 0
                && cameraRegionReadySections == cameraRegionRequiredSections;
    }

    private void evaluateRegionSection(
            RtSectionRegionState state,
            long sectionKey,
            long epoch
    ) {
        if (!state.present) return;
        RtSectionResidencyLedger.Entry resident = ledger.current(sectionKey);
        if (state.empty) {
            if (resident != null) recordCameraRegionStale(sectionKey, state, resident);
            return;
        }
        cameraRegionRequiredSections++;
        if (!state.ready) {
            cameraRegionMissingSections++;
            return;
        }
        if (resident == null || !resident.matches(state) || resident.evicting) {
            if (cameraCoverage.covers(sectionKey, state)) {
                cameraRegionReadySections++;
                cameraRegionAcceptedEmptySections++;
                return;
            }
            recordCameraRegionStale(sectionKey, state, resident);
            return;
        }
        cameraRegionReadySections++;
        cameraRegionResidentSections++;
    }

    private void recordCameraRegionStale(
            long sectionKey,
            RtSectionRegionState state,
            RtSectionResidencyLedger.Entry resident
    ) {
        cameraRegionStaleSections++;
        if (cameraRegionFirstStaleSection == NO_SECTION) {
            cameraRegionFirstStaleSection = sectionKey;
            cameraRegionFirstStaleMismatchMask = resident == null ? 0x80
                    : mismatchMask(state, resident);
            cameraRegionFirstStaleStateRecordGeneration = state.recordGeneration;
            cameraRegionFirstStaleResidentRecordGeneration = resident == null ? 0L : resident.recordGeneration;
            cameraRegionFirstStaleStateChunkGeneration = state.chunkGeneration;
            cameraRegionFirstStaleResidentChunkGeneration = resident == null ? 0L : resident.chunkGeneration;
            cameraRegionFirstStaleStateGeometryRevision = state.geometryInputRevision;
            cameraRegionFirstStaleResidentGeometryRevision = resident == null ? 0L : resident.geometryInputRevision;
            cameraRegionFirstStaleStateShadingRevision = state.shadingInputRevision;
            cameraRegionFirstStaleResidentShadingRevision = resident == null ? 0L : resident.shadingInputRevision;
            cameraRegionFirstStaleStateLightRevision = state.lightRevision;
            cameraRegionFirstStaleResidentLightRevision = resident == null ? 0L : resident.lightRevision;
            cameraRegionFirstStaleStateBiomeRevision = state.biomeTintRevision;
            cameraRegionFirstStaleResidentBiomeRevision = resident == null ? 0L : resident.biomeTintRevision;
        }
    }

    private static int mismatchMask(RtSectionRegionState state, RtSectionResidencyLedger.Entry resident) {
        int mask = 0;
        if (state.levelEpoch != resident.levelEpoch) mask |= 1;
        if (state.recordGeneration != resident.recordGeneration) mask |= 2;
        if (state.chunkGeneration != resident.chunkGeneration) mask |= 4;
        if (state.geometryInputRevision != resident.geometryInputRevision) mask |= 8;
        if (state.shadingInputRevision != resident.shadingInputRevision) mask |= 16;
        if (state.lightRevision != resident.lightRevision) mask |= 32;
        if (state.biomeTintRevision != resident.biomeTintRevision) mask |= 64;
        return mask;
    }

    private boolean matchesPending(long sectionKey, long levelEpoch, long generation) {
        return evictions.matchesPending(sectionKey, levelEpoch, generation);
    }

    private boolean matchesHeld(long sectionKey, long levelEpoch, long generation) {
        return evictions.matchesHeld(sectionKey, levelEpoch, generation);
    }

    private void pruneCameraCoverage() {
        if (!priority.ready()) {
            cameraCoverage.clear();
            return;
        }
        long epoch = registry.levelEpoch();
        cameraCoverage.retain(key -> isCameraRegionRequired(key, epoch));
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
