package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtSceneCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundSectionEpoch;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtSuccessorWorkLedger;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererFrameTransactionExecutor;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtScenePresentationGate;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtStableSceneCoverage;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.NativeTerrainOwnership;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Owns the renderer-side terrain authority transaction.
 *
 * <p>Minecraft visibility, retained source pins, CPU mesh admission, native
 * foreground work and the presented successor are different lifecycle stages
 * of one transaction. Keeping their transitions here prevents frame-end,
 * bootstrap and presentation paths from independently inferring coverage.</p>
 */
final class RendererForegroundCoordinator {
    private static final int BACKFILL_MAX_SECTIONS_PER_FRAME = 256;
    private static final long BACKFILL_MAX_BYTES_PER_FRAME = 256L * 1024L * 1024L;

    private final SceneDatabase sceneDatabase;
    private final RendererSceneIngress sceneIngress;
    private final RendererPublicationState publicationState;
    private final RendererSceneAuthority sceneAuthority;
    private final RendererUpdateLoop updateLoop;
    private final SectionMeshCache sectionMeshCache;
    private final RtCore rtCore;
    private final RtForegroundSectionEpoch foregroundEpoch;
    private final RtTakeoverTelemetry takeoverTelemetry;
    private final RendererFrameTransactionExecutor frameTransactions;
    private final BooleanSupplier committedFrame;
    private final RendererVisiblePublishTiming visiblePublishTiming = new RendererVisiblePublishTiming();
    private final Set<SectionKey> submittedBackfillSections = new HashSet<>();

    RendererForegroundCoordinator(
            SceneDatabase sceneDatabase,
            RendererSceneIngress sceneIngress,
            RendererPublicationState publicationState,
            RendererSceneAuthority sceneAuthority,
            RendererUpdateLoop updateLoop,
            SectionMeshCache sectionMeshCache,
            RtCore rtCore,
            RtForegroundSectionEpoch foregroundEpoch,
            RtTakeoverTelemetry takeoverTelemetry,
            RendererFrameTransactionExecutor frameTransactions,
            BooleanSupplier committedFrame
    ) {
        this.sceneDatabase = Objects.requireNonNull(sceneDatabase, "sceneDatabase");
        this.sceneIngress = Objects.requireNonNull(sceneIngress, "sceneIngress");
        this.publicationState = Objects.requireNonNull(publicationState, "publicationState");
        this.sceneAuthority = Objects.requireNonNull(sceneAuthority, "sceneAuthority");
        this.updateLoop = Objects.requireNonNull(updateLoop, "updateLoop");
        this.sectionMeshCache = Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        this.rtCore = Objects.requireNonNull(rtCore, "rtCore");
        this.foregroundEpoch = Objects.requireNonNull(foregroundEpoch, "foregroundEpoch");
        this.takeoverTelemetry = Objects.requireNonNull(takeoverTelemetry, "takeoverTelemetry");
        this.frameTransactions = Objects.requireNonNull(frameTransactions, "frameTransactions");
        this.committedFrame = Objects.requireNonNull(committedFrame, "committedFrame");
        foregroundEpoch.requireInitialViewSettlement();
    }

    void resetWorld() {
        sceneAuthority.reset();
        sceneIngress.resetTerrainResidency();
        publicationState.resetRendererView();
        submittedBackfillSections.clear();
    }

    RendererViewState latestRendererView() {
        return publicationState.latestRendererView();
    }

    Set<SectionKey> bootstrapForegroundSectionKeys() {
        return foregroundEpoch.frozenSectionKeys();
    }

    Set<SectionKey> sourcePreparationSectionKeys() {
        Set<SectionKey> preparedSections = sectionMeshCache
                .snapshotKnownRenderableSections()
                .resolvedSectionKeys();
        return foregroundEpoch.sourcePreparationSectionKeys(
                publicationState.latestRendererView(),
                !committedFrame.getAsBoolean(),
                preparedSections
        );
    }

    RtSuccessorWorkLedger successorWorkLedger() {
        return foregroundEpoch.successorWorkLedger();
    }

    long successorGeneration() {
        return foregroundEpoch.successorGeneration();
    }

    ReuseCoverage foregroundReuseCoverage(Set<SectionKey> requestedSectionKeys) {
        Objects.requireNonNull(requestedSectionKeys, "requestedSectionKeys");
        if (requestedSectionKeys.isEmpty()) {
            return ReuseCoverage.NONE;
        }
        PackedSectionMembership residentSources = sceneDatabase.residentSectionSourceMembership();
        if (residentSources.containsAll(requestedSectionKeys)) {
            return ReuseCoverage.RESIDENT_SOURCE;
        }
        NativeTerrainOwnership nativeOwnership = rtCore.nativeTerrainOwnership();
        return sectionMeshCache.hasReusableOutputForAll(
                requestedSectionKeys,
                key -> residentSources.contains(key) || nativeOwnership.ownsExactSection(key)
        )
                ? ReuseCoverage.RETAINED_RENDERER_OUTPUT
                : ReuseCoverage.NONE;
    }

    Set<SectionKey> missingReusableForegroundSections(Set<SectionKey> requestedSectionKeys) {
        Objects.requireNonNull(requestedSectionKeys, "requestedSectionKeys");
        if (requestedSectionKeys.isEmpty()) {
            return Set.of();
        }
        PackedSectionMembership residentSources = sceneDatabase.residentSectionSourceMembership();
        NativeTerrainOwnership nativeOwnership = rtCore.nativeTerrainOwnership();
        return sectionMeshCache.sectionsRequiringSourceRecovery(
                requestedSectionKeys,
                key -> residentSources.contains(key) || nativeOwnership.ownsExactSection(key)
        );
    }

    boolean hasCommittedTerrainChunk(int chunkX, int chunkZ) {
        return foregroundEpoch.committedFrontContainsChunk(chunkX, chunkZ);
    }

    void observeVisibleSections(List<SectionKey> visibleSectionKeys, List<SectionKey> drawableSectionKeys) {
        observeVisibleSections(RendererRasterSectionObservation.capture(
                publicationState.nextRasterObservationRevision(),
                PackedSectionMembership.canonicalDistinct(visibleSectionKeys),
                PackedSectionMembership.canonicalDistinct(drawableSectionKeys)
        ));
    }

    void observeVisibleSections(
            PackedSectionMembership visibleSections,
            PackedSectionMembership drawableSections
    ) {
        observeVisibleSections(RendererRasterSectionObservation.capture(
                publicationState.nextRasterObservationRevision(),
                visibleSections,
                drawableSections
        ));
    }

    private void observeVisibleSections(RendererRasterSectionObservation observation) {
        long stageStartNanos = System.nanoTime();
        Objects.requireNonNull(observation, "observation");
        publicationState.publishRasterSectionObservation(observation);
        List<SectionKey> visibleSectionKeys = observation.visibleSectionKeys();
        List<SectionKey> drawableSectionKeys = observation.drawableSectionKeys();
        boolean replacementCommitted = committedFrame.getAsBoolean();
        RtStableSceneCoverage.Decision coverageDecision = sceneAuthority.observe(
                replacementCommitted,
                updateLoop.latestFrameState(),
                observation.visibleMembership(),
                stageStartNanos
        );
        visiblePublishTiming.recordCoverageObservation(
                visibleSectionKeys.size(),
                drawableSectionKeys.size(),
                coverageDecision.publish()
                        ? coverageDecision.coverage().size()
                        : publicationState.latestRendererView().visibleSectionKeys().size()
        );
        visiblePublishTiming.recordOwnerDecision(coverageDecision);
        if (!coverageDecision.publish()) {
            visiblePublishTiming.recordSuppressedRasterObservation(coverageDecision.reason());
            visiblePublishTiming.viewMicros += elapsedMicros(stageStartNanos);
            visiblePublishTiming.calls++;
            visiblePublishTiming.maybeLog();
            return;
        }

        List<SectionKey> stableCoverageKeys = coverageDecision.coverage();
        RendererViewState previous = publicationState.latestRendererView();
        RendererViewState candidate = RendererViewState.host(
                previous.revision(),
                updateLoop.latestFrameState(),
                coverageDecision.membership()
        );
        if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            visiblePublishTiming.recordViewDelta(previous, candidate);
        }
        if (!previous.authoritative()
                || previous.cameraValid() != candidate.cameraValid()
                || previous.cameraSectionX() != candidate.cameraSectionX()
                || previous.cameraSectionY() != candidate.cameraSectionY()
                || previous.cameraSectionZ() != candidate.cameraSectionZ()
                || !previous.visibleSectionKeys().equals(candidate.visibleSectionKeys())) {
            publicationState.publishRendererView(RendererViewState.host(
                    publicationState.nextRendererViewRevision(),
                    updateLoop.latestFrameState(),
                    candidate.visibleSectionMembership()
            ));
        }
        visiblePublishTiming.viewMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();

        Set<SectionKey> renderableSections = sectionMeshCache.snapshotKnownRenderableSections().sectionKeys();
        List<SectionKey> authorityDrawableSectionKeys = RendererSceneAuthority.drawableSectionsWithinCoverage(
                replacementCommitted,
                stableCoverageKeys,
                drawableSectionKeys,
                renderableSections
        );
        int renderableIntersection = overlapCount(coverageDecision.membership(), renderableSections);
        RtTakeoverTimeline.logEdgeOnce(
                "mcVisible:" + publicationState.latestRendererView().revision(),
                "mcVisibleArrived",
                "viewRevision=" + publicationState.latestRendererView().revision()
                        + ", visibleSections=" + stableCoverageKeys.size()
                        + ", drawableSections=" + drawableSectionKeys.size()
                        + ", renderableSections=" + renderableSections.size()
                        + ", renderableIntersection=" + renderableIntersection
                        + ", frozenSections=" + foregroundEpoch.frozenSectionKeys().size()
        );
        visiblePublishTiming.renderableMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();

        foregroundEpoch.observeVisibleSections(
                updateLoop.latestFrameState(),
                publicationState.latestRendererView().revision(),
                stableCoverageKeys,
                coverageDecision.membership(),
                authorityDrawableSectionKeys
        );
        foregroundEpoch.captureSuccessorGeneration(publicationState.latestRendererView());
        visiblePublishTiming.epochMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();

        dumpCausalityOnCommittedFrontDivergence(stableCoverageKeys.size());
        takeoverTelemetry.observeForegroundEpoch(
                publicationState.latestRendererView().revision(),
                foregroundEpoch.frozenSectionKeys()
        );
        visiblePublishTiming.loadingMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();

        updateLoop.updateForegroundSectionKeys(
                foregroundEpoch.bootstrapPrioritySectionKeys(!committedFrame.getAsBoolean())
        );
        visiblePublishTiming.foregroundQueueMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        acceptRtAuthoritativeBuildView();
        visiblePublishTiming.nativeViewMicros += elapsedMicros(stageStartNanos);
        visiblePublishTiming.calls++;
        visiblePublishTiming.maybeLog();
    }

    void observeTerrainResidency(TerrainResidencySnapshot snapshot) {
        RendererSceneIngress.ResidencyApplyResult ingressResult = sceneIngress.onTerrainResidency(snapshot);
        if (ingressResult == RendererSceneIngress.ResidencyApplyResult.APPLIED) {
            sceneAuthority.applyTerrainResidency(snapshot);
            /*
             * Terrain publications can arrive once per dropped Minecraft chunk. The epoch must
             * install its presentation tombstone immediately, but rebuilding and publishing a
             * complete successor here turns horizontal movement into one O(world) transaction per
             * chunk. SceneDatabase already preserves every authoritative removal until the next
             * renderer drain; observeUpdateStages() therefore publishes one coalesced successor
             * replacement from the committed frame batch without weakening the stale-frame fence.
             */
            foregroundEpoch.observeTerrainResidency(snapshot, sceneDatabase.removalProvenance());
        }
    }

    void advanceAfterPresentation() {
        RendererViewState authorityView = publicationState.latestRendererView();
        boolean residencyPublicationPending = sceneAuthority.hasUnpublishedTerrainResidency();
        if (!residencyPublicationPending && foregroundEpoch.successorAuthoritySettled(authorityView)) {
            return;
        }
        if (residencyPublicationPending) {
            observeVisibleSections(publicationState.latestRasterSectionObservation());
            authorityView = publicationState.latestRendererView();
        }
        if (!foregroundEpoch.captureSuccessorGeneration(authorityView)) {
            return;
        }
        updateLoop.updateForegroundSectionKeys(foregroundEpoch.bootstrapPrioritySectionKeys(false));
        acceptRtAuthoritativeBuildView();
    }

    void observeUpdateStages(RendererFrameUpdate update) {
        if (observeExplicitWorldRemovalEvidence(update)) {
            publishRetiredSuccessorMembership();
        }
        if (update == null || update.commitPlan().sectionMeshCount() <= 0) {
            return;
        }
        foregroundEpoch.observeSuccessorTopologyChanges(update.commitPlan().sectionMeshes().keySet());
        takeoverTelemetry.observeStage(
                RtTakeoverTelemetry.Stage.FIRST_CPU_MESH_UPDATE,
                "frameSequence=" + update.frameState().sequence()
                        + ", sectionMeshes=" + update.commitPlan().sectionMeshCount()
                        + ", triangles=" + update.commitPlan().sectionTriangles()
                        + ", pendingCpuBuilds=" + update.backlogSnapshot().pendingCpuBuilds()
                        + ", completedWaiting=" + update.backlogSnapshot().completedCpuBuildsWaiting()
        );
        if (refreshSuccessorTopology()) {
            acceptRtAuthoritativeBuildView();
        }
    }

    private boolean observeExplicitWorldRemovalEvidence(RendererFrameUpdate update) {
        if (update == null) {
            return false;
        }
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (commitPlan.removedSections().isEmpty() && commitPlan.unloadedChunks().isEmpty()) {
            return false;
        }
        return foregroundEpoch.observeExplicitWorldRemovals(
                commitPlan.removedSections(),
                commitPlan.unloadedChunks(),
                sceneDatabase.removalProvenance()
        );
    }

    /** Publishes one successor-retirement transaction to every downstream lifecycle owner. */
    private void publishRetiredSuccessorMembership() {
        if (committedFrame.getAsBoolean()) {
            /*
             * A lifetime retirement invalidates the old successor transaction even when some of
             * its members survive. Replace it from the latest versioned authority before native
             * publication so continuous movement cannot turn an in-flight generation into a
             * deletion-only queue. The replacement remains bounded; complete resident authority
             * is never published as one native transaction.
             */
            foregroundEpoch.replaceSuccessorGenerationAfterRetirement(
                    publicationState.latestRendererView()
            );
        }
        updateLoop.updateForegroundSectionKeys(
                foregroundEpoch.bootstrapPrioritySectionKeys(!committedFrame.getAsBoolean())
        );
        acceptRtAuthoritativeBuildView();
    }

    void publishBootstrapGeneration(RendererFrameUpdate update) {
        if (committedFrame.getAsBoolean() || update == null || !update.frameState().valid()) {
            return;
        }
        updateLoop.maybeDumpFirstFrontCpuFlightRecorder(foregroundEpoch.frozenSectionKeys());
        LinkedHashSet<SectionKey> completedRenderableSectionKeys = new LinkedHashSet<>();
        for (var mesh : update.commitPlan().sectionMeshes().values()) {
            if (mesh.triangleCount() > 0) {
                completedRenderableSectionKeys.add(mesh.key());
            }
        }
        if (!foregroundEpoch.observeCompletedBootstrapGeneration(
                update.frameState(),
                update.commitPlan().sectionContentRevisions(),
                Set.copyOf(completedRenderableSectionKeys),
                updateLoop.snapshotPendingTerrainSectionRevisions()
        )) {
            Map<SectionKey, Long> completedRevisions = new java.util.LinkedHashMap<>();
            for (SectionKey key : completedRenderableSectionKeys) {
                Long revision = update.commitPlan().sectionContentRevisions().get(key);
                if (revision != null) {
                    completedRevisions.put(key, revision);
                }
            }
            if (!completedRevisions.isEmpty()) {
                RendererUpdateLoop.PendingTerrainProvenance provenance =
                        updateLoop.pendingTerrainProvenance(Map.copyOf(completedRevisions));
                RtTakeoverTimeline.logEdgeOnce(
                        "bootstrapRejectProvenance:" + provenance.signature(),
                        "bootstrapRejectProvenance",
                        provenance.asLogFragment()
                );
            }
            return;
        }
        takeoverTelemetry.observeForegroundEpoch(
                publicationState.latestRendererView().revision(),
                foregroundEpoch.frozenSectionKeys()
        );
        updateLoop.updateForegroundSectionKeys(
                foregroundEpoch.bootstrapPrioritySectionKeys(!committedFrame.getAsBoolean())
        );
        acceptRtAuthoritativeBuildView();
    }

    void observeBridgeTerrainBacklog(
            RendererFrameState frameState,
            int renderDistanceSections,
            Set<ChunkKey> pendingBridgeChunkKeys,
            Set<SectionKey> pendingBridgeSectionKeys
    ) {
        foregroundEpoch.observeBridgeTerrainBacklog(
                frameState,
                renderDistanceSections,
                pendingBridgeChunkKeys,
                pendingBridgeSectionKeys
        );
    }

    void observeLoadingFrame(
            RendererFrameState frameState,
            int renderDistanceSections,
            boolean loadingScreenActive,
            Set<SectionKey> pendingTerrainSectionKeys
    ) {
        foregroundEpoch.observeLoadingFrame(
                frameState,
                sectionMeshCache,
                renderDistanceSections,
                loadingScreenActive,
                pendingTerrainSectionKeys
        );
    }

    void publishForegroundEpochTelemetry() {
        takeoverTelemetry.observeForegroundEpoch(
                publicationState.latestRendererView().revision(),
                foregroundEpoch.frozenSectionKeys()
        );
    }

    Set<SectionKey> bootstrapPrioritySectionKeys() {
        return foregroundEpoch.bootstrapPrioritySectionKeys(!committedFrame.getAsBoolean());
    }

    Set<SectionKey> successorPrioritySectionKeys() {
        return foregroundEpoch.bootstrapPrioritySectionKeys(false);
    }

    void acceptRtAuthoritativeBuildView() {
        RendererViewState currentView = publicationState.latestRendererView();
        boolean firstWorldFrontCommitted = committedFrame.getAsBoolean();
        refreshSuccessorTopology();
        RendererViewState nativeBuildView = foregroundEpoch.nativeBuildGenerationView(
                currentView,
                updateLoop.latestFrameState(),
                !firstWorldFrontCommitted
        );
        rtCore.acceptForegroundWork(new RendererForegroundWork(
                nativeBuildView,
                foregroundEpoch.successorGeneration(),
                foregroundEpoch.nativeFrontSectionKeys()
        ));
    }

    private boolean refreshSuccessorTopology() {
        boolean changed = foregroundEpoch.refreshSuccessorTopology(
                sectionMeshCache.snapshotKnownRenderableSections()
        );
        if (changed) {
            updateLoop.updateForegroundSectionKeys(
                    foregroundEpoch.bootstrapPrioritySectionKeys(!committedFrame.getAsBoolean())
            );
        }
        return changed;
    }

    RendererFrameUpdate maybeSubmitRtMeshBackfill(RendererFrameUpdate baseUpdate) {
        if (rtCore.state() != RtCore.State.READY_FOR_SCENE_UPDATES) {
            submittedBackfillSections.clear();
            return null;
        }

        RendererUpdateLoop.BacklogSnapshot backlog = baseUpdate.backlogSnapshot();
        Set<SectionKey> requestedSections = activeRtBuildSectionKeys();
        if (requestedSections.isEmpty()) {
            submittedBackfillSections.clear();
            return null;
        }

        NativeTerrainOwnership nativeOwnership = rtCore.nativeTerrainOwnership();
        /*
         * CPU staging can be discarded only after an exact native owner exists. A source-only
         * publication retains the compact FarField proxy, not enough data to rebuild the exact
         * Base BLAS; treating it as exact ownership would create unrecoverable terrain if its
         * CPU mesh disappeared. SectionMeshCache independently applies its bounded LRU to older
         * staging entries and asks SceneDatabase for a new voxel source when exact coverage is
         * later needed.
         */
        sectionMeshCache.releaseTransferredToRt(nativeOwnership::ownsExactSection);
        /*
         * Camera-local residency advances as an equal-cardinality sliding window. A scalar
         * built+pending count therefore cannot prove convergence: 4096 old sections and 4096
         * requested sections have the same count while sharing no membership. The immutable
         * authority identity plus its coverage proof is the only O(1) completion fast path;
         * every other generation must reach the exact membership reconciliation below.
         */
        if (nativeOwnership.authoritativeForegroundSectionKeys() == requestedSections
                && nativeOwnership.authoritativeForegroundFullyActive()) {
            submittedBackfillSections.clear();
            return null;
        }
        submittedBackfillSections.retainAll(requestedSections);
        submittedBackfillSections.removeIf(nativeOwnership::ownsSection);
        Set<SectionKey> missingNativeOwnership = missingNativeTerrainSections(
                requestedSections,
                nativeOwnership::ownsExactSection,
                updateLoop.snapshotPendingTerrainSectionKeys(),
                submittedBackfillSections
        );
        if (!missingNativeOwnership.isEmpty()) {
            updateLoop.requestResidentSectionRebuilds(missingNativeOwnership);
        }

        SectionMeshCache.BackfillBatch backfill = sectionMeshCache.snapshotRenderableBackfill(
                nativeOwnership::ownsExactSection,
                requestedSections,
                BACKFILL_MAX_SECTIONS_PER_FRAME,
                BACKFILL_MAX_BYTES_PER_FRAME
        );
        if (backfill.isEmpty()) {
            return null;
        }

        RendererFrameUpdate backfillUpdate = RendererFrameUpdate.rtMeshBackfill(
                backfill,
                baseUpdate.frameState(),
                backlog
        );
        RendererFrameTransactionExecutor.Execution execution = frameTransactions.submit(
                RendererFrameTransactionExecutor.Source.MESH_BACKFILL,
                backfillUpdate
        );
        if (execution.accepted() && execution.stateAfter() == RtCore.State.READY_FOR_SCENE_UPDATES) {
            rememberSubmittedFrameUpdate(backfillUpdate);
        }
        return backfillUpdate;
    }

    void rememberSubmittedFrameUpdate(RendererFrameUpdate update) {
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (!commitPlan.hasTerrainWork()) {
            return;
        }
        if (commitPlan.fullResyncRequested()) {
            submittedBackfillSections.clear();
        }
        submittedBackfillSections.removeAll(commitPlan.removedSections());
        for (var mesh : commitPlan.sectionMeshes().values()) {
            if (mesh.triangleCount() > 0) {
                submittedBackfillSections.add(mesh.key());
            } else {
                submittedBackfillSections.remove(mesh.key());
            }
        }
    }

    private Set<SectionKey> activeRtBuildSectionKeys() {
        return foregroundEpoch.bootstrapPrioritySectionKeys(!committedFrame.getAsBoolean());
    }

    RtScenePresentationGate.Decision evaluateCompletedFrame(RtCore.SharedFrameState sharedFrameState) {
        return foregroundEpoch.evaluateCompletedFrame(
                updateLoop.latestFrameState(),
                sectionMeshCache,
                sharedFrameState,
                rtCore.sceneReadiness()
        );
    }

    RtScenePresentationGate.Decision evaluatePresentationFrame(
            RtCore.SharedFrameState sharedFrameState,
            RtSceneReadiness readiness
    ) {
        PendingTerrainMetadata pendingTerrain = updateLoop.snapshotPendingTerrainMetadata();
        return foregroundEpoch.evaluatePresentationFrame(
                updateLoop.latestFrameState(),
                sectionMeshCache,
                pendingTerrain.sectionKeys(),
                pendingTerrain.revisions(),
                pendingTerrain.sourceFlags(),
                sharedFrameState,
                readiness
        );
    }

    void commitPresentedFrame(RtCore.SharedFrameState sharedFrameState) {
        foregroundEpoch.commitPresentedFrame(updateLoop.latestFrameState(), sectionMeshCache, sharedFrameState);
    }

    RtForegroundSectionEpoch.CommittedFrontDiagnostic committedFrontDiagnostic() {
        return foregroundEpoch.committedFrontDiagnostic();
    }

    Set<SectionKey> committedFrontSectionKeys() {
        return foregroundEpoch.committedFrontSectionKeys();
    }

    long committedFrontViewRevision() {
        return foregroundEpoch.committedFrontViewRevision();
    }

    int resolvedEmptySuccessorSectionCount() {
        return foregroundEpoch.resolvedEmptySuccessorSectionCount();
    }

    long activeBuildGenerationViewRevision() {
        return foregroundEpoch.activeBuildGenerationViewRevision(!committedFrame.getAsBoolean());
    }

    private void dumpCausalityOnCommittedFrontDivergence(int visibleSectionCount) {
        if (!RtSceneCausalityRecorder.enabled() || visibleSectionCount <= 0 || !committedFrame.getAsBoolean()) {
            return;
        }
        int committedSectionCount = foregroundEpoch.committedFrontSectionKeys().size();
        if (committedSectionCount <= 0
                || visibleSectionCount <= Math.multiplyExact(committedSectionCount, 2)) {
            return;
        }
        RtSceneCausalityRecorder.dumpOnce(
                "committedFrontDivergence:visible=" + visibleSectionCount + ",committed=" + committedSectionCount,
                updateLoop.latestFrameState().sequence()
        );
    }

    static boolean shouldSubmitRtMeshBackfill(
            RendererUpdateLoop.BacklogSnapshot backlog,
            RtSceneReadiness readiness
    ) {
        Objects.requireNonNull(backlog, "backlog");
        return shouldSubmitRtMeshBackfill(backlog.rtCoverageReferenceSections(), backlog, readiness);
    }

    static boolean shouldSubmitRtMeshBackfill(
            int requestedRtSections,
            RendererUpdateLoop.BacklogSnapshot backlog,
            RtSceneReadiness readiness
    ) {
        Objects.requireNonNull(backlog, "backlog");
        Objects.requireNonNull(readiness, "readiness");
        if (requestedRtSections < 0) {
            throw new IllegalArgumentException("requestedRtSections must not be negative");
        }
        long accounted = (long) readiness.builtSectionInstances() + readiness.pendingRtSectionBuilds();
        return requestedRtSections > accounted;
    }

    static Set<SectionKey> missingNativeTerrainSections(
            Set<SectionKey> requestedSections,
            Set<SectionKey> nativeOwnedSections
    ) {
        Objects.requireNonNull(nativeOwnedSections, "native owned sections");
        return missingNativeTerrainSections(requestedSections, nativeOwnedSections::contains, Set.of(), Set.of());
    }

    static Set<SectionKey> missingNativeTerrainSections(
            Set<SectionKey> requestedSections,
            Set<SectionKey> nativeOwnedSections,
            Set<SectionKey> pendingRendererSections,
            Set<SectionKey> submittedSections
    ) {
        Objects.requireNonNull(nativeOwnedSections, "native owned sections");
        return missingNativeTerrainSections(
                requestedSections,
                nativeOwnedSections::contains,
                pendingRendererSections,
                submittedSections
        );
    }

    static Set<SectionKey> missingNativeTerrainSections(
            Set<SectionKey> requestedSections,
            Predicate<SectionKey> nativeOwnsSection,
            Set<SectionKey> pendingRendererSections,
            Set<SectionKey> submittedSections
    ) {
        Objects.requireNonNull(requestedSections, "requested sections");
        Objects.requireNonNull(nativeOwnsSection, "nativeOwnsSection");
        Objects.requireNonNull(pendingRendererSections, "pending renderer sections");
        Objects.requireNonNull(submittedSections, "submitted sections");
        Set<SectionKey> missing = new LinkedHashSet<>();
        for (SectionKey requestedSection : requestedSections) {
            if (!nativeOwnsSection.test(requestedSection)
                    && !pendingRendererSections.contains(requestedSection)
                    && !submittedSections.contains(requestedSection)) {
                missing.add(requestedSection);
            }
        }
        return Set.copyOf(missing);
    }

    static Set<SectionKey> accountedTerrainSections(
            Set<SectionKey> nativeOwnedSections,
            Set<SectionKey> pendingRendererSections,
            Set<SectionKey> submittedSections
    ) {
        Objects.requireNonNull(nativeOwnedSections, "native owned sections");
        Objects.requireNonNull(pendingRendererSections, "pending renderer sections");
        Objects.requireNonNull(submittedSections, "submitted sections");
        Set<SectionKey> accounted = new LinkedHashSet<>(nativeOwnedSections);
        accounted.addAll(pendingRendererSections);
        accounted.addAll(submittedSections);
        return Set.copyOf(accounted);
    }

    static int overlapCount(PackedSectionMembership requiredSections, Set<SectionKey> available) {
        Objects.requireNonNull(requiredSections, "requiredSections");
        Objects.requireNonNull(available, "available");
        int matches = 0;
        for (SectionKey key : available) {
            if (requiredSections.contains(key)) {
                matches++;
            }
        }
        return matches;
    }

    private static long elapsedMicros(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000L;
    }

    enum ReuseCoverage {
        NONE,
        RESIDENT_SOURCE,
        RETAINED_RENDERER_OUTPUT
    }
}
