package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Owns the finite section epoch that may take over Minecraft's world surface.
 *
 * <p>Minecraft's loading lifecycle waits for the player's section, while world
 * streaming beyond the camera continues indefinitely. Waiting for the global
 * renderer revision therefore turns presentation readiness into a moving target.
 * The loading handoff instead freezes one finite renderer-owned camera-local
 * generation when Minecraft publishes its first visible frustum. That
 * authoritative visible set must be wholly covered by the frozen
 * generation or it atomically becomes the new required generation. RT can build
 * this transaction while {@code LevelLoadingScreen} still covers the world and
 * may present only after a shared frame proves complete generation coverage.</p>
 */
final class RtForegroundSectionEpoch {
    static final String READY_REASON = "foregroundSectionEpochReady";
    static final String INVALID_FRAME_STATE_REASON = "foregroundSectionEpochMissingFrameState";
    static final String EMPTY_EPOCH_REASON = "foregroundSectionEpochEmpty";
    static final String MISSING_SHARED_SECTIONS_REASON = "foregroundSectionEpochMissingSharedSections";
    static final String PENDING_FOREGROUND_SECTIONS_REASON = "foregroundSectionEpochPendingSections";
    private static final int MIN_PACKET_RESIDENT_PREWARM_SECTIONS = 2;

    private CameraSection cameraSection;
    private CameraSection visibleSectionsCamera;
    private List<SectionKey> visibleSectionKeys = List.of();
    private Set<SectionKey> authoritativeVisibleSectionKeys = Set.of();
    private Set<SectionKey> loadingCandidate = Set.of();
    private Set<SectionKey> frozenEpoch = Set.of();
    private final Map<SectionKey, Long> completedBootstrapRenderableRevisions = new LinkedHashMap<>();
    private Set<SectionKey> invalidatedSectionKeys = Set.of();
    private Set<SectionKey> committedFrontSectionKeys = Set.of();
    /*
     * A committed front is a GPU generation, not merely a set of positions.
     * Keep the exact content revisions that reached the presented shared frame
     * so a later coverage rejection can prove whether a key disappeared or a
     * newer CPU/native generation was mixed into the comparison.
     */
    private Map<SectionKey, Long> committedFrontSectionContentRevisions = Map.of();
    private long committedFrontViewRevision = -1L;
    private boolean loadingCandidateObserved;
    private long renderableSectionRevision = -1L;
    private int renderDistanceSections;
    private Set<ChunkKey> pendingBridgeChunkKeys = Set.of();
    private Set<SectionKey> pendingBridgeSectionKeys = Set.of();
    private long lastVisibleLogSignature = Long.MIN_VALUE;
    private long lastCandidateLogSignature = Long.MIN_VALUE;
    private long lastBootstrapGenerationDiagnosticSignature = Long.MIN_VALUE;
    private long lastCommittedRejectSignature = Long.MIN_VALUE;
    private long lastPendingFrozenDiagnosticSignature = Long.MIN_VALUE;
    private CommittedFrontDiagnostic lastCommittedFrontDiagnostic = CommittedFrontDiagnostic.unavailable();

    synchronized void observeVisibleSections(
            RendererFrameState frameState,
            List<SectionKey> observedVisibleSectionKeys,
            List<SectionKey> observedDrawableSectionKeys
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(observedVisibleSectionKeys, "observedVisibleSectionKeys");
        Objects.requireNonNull(observedDrawableSectionKeys, "observedDrawableSectionKeys");
        if (!Set.copyOf(observedVisibleSectionKeys).containsAll(observedDrawableSectionKeys)) {
            throw new IllegalArgumentException("drawable sections must be a subset of visible sections");
        }
        if (!frameState.valid()) {
            reset();
            return;
        }
        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }
        boolean viewRelevanceChanged = currentCameraSection.equals(visibleSectionsCamera)
                && !Set.copyOf(visibleSectionKeys).equals(Set.copyOf(observedVisibleSectionKeys));
        if (viewRelevanceChanged && !loadingCandidateObserved) {
            resetHandoff();
        }
        visibleSectionsCamera = currentCameraSection;
        visibleSectionKeys = List.copyOf(observedVisibleSectionKeys);
        authoritativeVisibleSectionKeys = Set.copyOf(observedVisibleSectionKeys);
        reconcileAuthoritativeVisibleGeneration();
        long visibleSignature = keySetSignature(observedVisibleSectionKeys);
        if (visibleSignature != lastVisibleLogSignature) {
            lastVisibleLogSignature = visibleSignature;
            MCVulkanRT.LOGGER.info(
                    "rt foreground input: T={}ms, edge=mcVisible, camera={}, sections={}, fingerprint=0x{}, candidateObserved={}, frozenSections={}",
                    RtTakeoverTimeline.elapsedMillis(),
                    currentCameraSection,
                    observedVisibleSectionKeys.size(),
                    Long.toUnsignedString(keyFingerprint(observedVisibleSectionKeys), 16),
                    loadingCandidateObserved,
                    frozenEpoch.size()
            );
        }
    }

    synchronized void observeVisibleSections(
            RendererFrameState frameState,
            List<SectionKey> observedDrawableSectionKeys
    ) {
        observeVisibleSections(frameState, observedDrawableSectionKeys, observedDrawableSectionKeys);
    }

    /**
     * Freezes the first renderer-owned, camera-local mesh generation before
     * Minecraft publishes its first visible frustum. The generation comes
     * directly from one completed CPU commit plan and is rejected while any of
     * its exact sections (or owning chunk packets) are still pending. This is
     * the Java-side equivalent of publishing a complete GPUScene generation:
     * native BLAS/TLAS work and the presentation proof consume the same keys.
     */
    synchronized boolean observeCompletedBootstrapGeneration(
            RendererFrameState frameState,
            Set<SectionKey> completedRenderableSectionKeys,
            Set<SectionKey> pendingTerrainSectionKeys
    ) {
        return observeCompletedBootstrapGeneration(
                frameState,
                zeroRevisions(completedRenderableSectionKeys),
                completedRenderableSectionKeys,
                zeroRevisions(pendingTerrainSectionKeys)
        );
    }

    /**
     * Accumulates completed section ownership across asynchronous CPU batches.
     *
     * <p>A completed batch is a dirty-update delta, not a complete scene. Like
     * UE GPUScene's persistent primitive storage, previously completed keys
     * remain owned until a later completed revision replaces or removes them.
     * A successor that is still pending prevents publication only for its key;
     * it must never erase clean keys completed by an earlier batch.</p>
     */
    synchronized boolean observeCompletedBootstrapGeneration(
            RendererFrameState frameState,
            Map<SectionKey, Long> completedSectionRevisions,
            Set<SectionKey> completedRenderableSectionKeys,
            Map<SectionKey, Long> pendingTerrainSectionRevisions
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(completedSectionRevisions, "completedSectionRevisions");
        Objects.requireNonNull(completedRenderableSectionKeys, "completedRenderableSectionKeys");
        Objects.requireNonNull(pendingTerrainSectionRevisions, "pendingTerrainSectionRevisions");
        if (!completedSectionRevisions.keySet().containsAll(completedRenderableSectionKeys)) {
            throw new IllegalArgumentException("completed revisions must cover every renderable section");
        }
        requireNonNegativeRevisions(completedSectionRevisions, "completed section");
        requireNonNegativeRevisions(pendingTerrainSectionRevisions, "pending terrain");
        if (!frameState.valid() || completedSectionRevisions.isEmpty() || !frozenEpoch.isEmpty()) {
            return false;
        }
        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }

        for (Map.Entry<SectionKey, Long> completed : completedSectionRevisions.entrySet()) {
            if (completedRenderableSectionKeys.contains(completed.getKey())) {
                completedBootstrapRenderableRevisions.put(completed.getKey(), completed.getValue());
            } else {
                completedBootstrapRenderableRevisions.remove(completed.getKey());
            }
        }
        Set<SectionKey> candidate = selectCameraLocalSections(
                frameState,
                completedBootstrapRenderableRevisions.keySet(),
                effectiveRenderDistance()
        );
        Set<SectionKey> pendingTerrainOverlap = pendingSuccessorOverlap(
                candidate,
                completedBootstrapRenderableRevisions,
                pendingTerrainSectionRevisions
        );
        Set<SectionKey> pendingBridgeOverlap = intersection(candidate, pendingBridgeSectionKeys);
        /*
         * ClientChunkCache has already made packet-resident columns available
         * before LevelExtractor publishes its first visible frustum. Give a
         * non-trivial local generation to the native BLAS/TLAS scheduler then,
         * but never let a singleton become a speculative world front. The
         * presentation gate below still requires Minecraft's visible authority.
         */
        if (candidate.size() < MIN_PACKET_RESIDENT_PREWARM_SECTIONS
                || !pendingTerrainOverlap.isEmpty()
                || !pendingBridgeOverlap.isEmpty()) {
            logBootstrapGenerationRejected(candidate, pendingTerrainOverlap, pendingBridgeOverlap);
            return false;
        }
        loadingCandidate = candidate;
        loadingCandidateObserved = true;
        frozenEpoch = candidate;
        MCVulkanRT.LOGGER.info(
                "rt foreground input: T={}ms, edge=frozen, source=packetResidentPrewarmGeneration, sections={}, fingerprint=0x{}",
                RtTakeoverTimeline.elapsedMillis(),
                frozenEpoch.size(),
                Long.toUnsignedString(keyFingerprint(frozenEpoch), 16)
        );
        return true;
    }

    /**
     * Returns the complete vanilla-published view while the first RT front is
     * still being built. This is deliberately broader than {@link #frozenEpoch}:
     * uncompiled sections are not presentation-eligible, but their chunk source
     * is already available and must receive meshing priority before vanilla
     * releases the loading screen. Once a front commits, steady state returns to
     * the finite presented epoch.
     */
    synchronized Set<SectionKey> bootstrapPrioritySectionKeys(boolean firstWorldFrontPending) {
        if (!firstWorldFrontPending || visibleSectionKeys.isEmpty()) {
            return frozenEpoch;
        }
        return Set.copyOf(visibleSectionKeys);
    }

    synchronized boolean refreshLoadingForegroundTransaction(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        if (!frameState.valid() || loadingCandidateObserved || renderDistanceSections <= 0) {
            return false;
        }
        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }
        SectionMeshCache.RenderableSectionsSnapshot renderableSections =
                sectionMeshCache.snapshotKnownRenderableSections();
        Set<SectionKey> candidate = authoritativeVisibleSectionKeys;
        if (candidate.isEmpty()) {
            return false;
        }
        renderableSectionRevision = renderableSections.revision();
        loadingCandidate = candidate;
        loadingCandidateObserved = true;
        frozenEpoch = candidate;
        MCVulkanRT.LOGGER.info(
                "rt foreground input: T={}ms, edge=frozen, source=authoritativeVisibleGeneration, sections={}, fingerprint=0x{}",
                RtTakeoverTimeline.elapsedMillis(),
                frozenEpoch.size(),
                Long.toUnsignedString(keyFingerprint(frozenEpoch), 16)
        );
        return true;
    }

    synchronized void observeBridgeTerrainBacklog(
            RendererFrameState frameState,
            int renderDistanceSections,
            Set<ChunkKey> pendingChunkKeys,
            Set<SectionKey> pendingSectionKeys
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(pendingChunkKeys, "pendingChunkKeys");
        Objects.requireNonNull(pendingSectionKeys, "pendingSectionKeys");
        if (renderDistanceSections <= 0) {
            throw new IllegalArgumentException("renderDistanceSections must be positive");
        }
        if (!frameState.valid()) {
            reset();
            return;
        }
        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }
        if (this.renderDistanceSections != renderDistanceSections) {
            resetHandoff();
        }
        this.renderDistanceSections = renderDistanceSections;
        pendingBridgeChunkKeys = Set.copyOf(pendingChunkKeys);
        pendingBridgeSectionKeys = Set.copyOf(pendingSectionKeys);
    }

    synchronized void observeLoadingFrame(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache,
            int renderDistanceSections,
            boolean loadingScreenActive,
            Set<SectionKey> pendingTerrainSectionKeys
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        Objects.requireNonNull(pendingTerrainSectionKeys, "pendingTerrainSectionKeys");
        if (renderDistanceSections <= 0) {
            throw new IllegalArgumentException("renderDistanceSections must be positive");
        }
        if (!frameState.valid()) {
            reset();
            return;
        }

        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }
        if (this.renderDistanceSections != renderDistanceSections) {
            resetHandoff();
            this.renderDistanceSections = renderDistanceSections;
        }
        SectionMeshCache.RenderableSectionsSnapshot renderableSections =
                sectionMeshCache.snapshotKnownRenderableSections();
        renderableSectionRevision = renderableSections.revision();
        Set<SectionKey> candidate = authoritativeVisibleSectionKeys;
        logCandidateEdge(
                "loadingEvaluate",
                loadingScreenActive,
                renderableSections.sectionKeys().size(),
                candidate,
                pendingTerrainSectionKeys.size()
        );
        if (!candidate.isEmpty() && !loadingCandidateObserved) {
            loadingCandidate = candidate;
            loadingCandidateObserved = true;
            // The same immutable view must reach RTCore before Minecraft is
            // released. Keeping it empty during loading used to make native
            // priority chase every newly resident section after the screen hid.
            frozenEpoch = candidate;
            MCVulkanRT.LOGGER.info(
                    "rt foreground input: T={}ms, edge=frozen, source=authoritativeVisibleGeneration, sections={}, fingerprint=0x{}",
                    RtTakeoverTimeline.elapsedMillis(),
                    frozenEpoch.size(),
                    Long.toUnsignedString(keyFingerprint(frozenEpoch), 16)
            );
        }
        if (loadingScreenActive) {
            return;
        }
        if (!loadingCandidateObserved) {
            if (candidate.isEmpty()) {
                return;
            }
        }
        freezeCurrentForegroundIfReady(frameState, sectionMeshCache);
    }

    synchronized RtScenePresentationGate.Decision evaluate(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache,
            Set<SectionKey> pendingTerrainSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys,
            RtSceneReadiness sceneReadiness
    ) {
        return evaluate(
                frameState,
                sectionMeshCache,
                pendingTerrainSectionKeys,
                nextRevisions(pendingTerrainSectionKeys),
                sharedFrameSectionKeys,
                zeroRevisions(sharedFrameSectionKeys),
                sceneReadiness
        );
    }

    synchronized RtScenePresentationGate.Decision evaluate(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache,
            Set<SectionKey> pendingTerrainSectionKeys,
            Map<SectionKey, Long> pendingTerrainSectionRevisions,
            Set<SectionKey> sharedFrameSectionKeys,
            Map<SectionKey, Long> sharedFrameSectionRevisions,
            RtSceneReadiness sceneReadiness
    ) {
        return evaluate(
                frameState,
                sectionMeshCache,
                pendingTerrainSectionKeys,
                pendingTerrainSectionRevisions,
                directContentFlags(pendingTerrainSectionKeys),
                sharedFrameSectionKeys,
                sharedFrameSectionRevisions,
                sceneReadiness
        );
    }

    synchronized RtScenePresentationGate.Decision evaluate(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache,
            Set<SectionKey> pendingTerrainSectionKeys,
            Map<SectionKey, Long> pendingTerrainSectionRevisions,
            Map<SectionKey, Integer> pendingTerrainSectionSourceFlags,
            Set<SectionKey> sharedFrameSectionKeys,
            Map<SectionKey, Long> sharedFrameSectionRevisions,
            RtSceneReadiness sceneReadiness
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        Objects.requireNonNull(pendingTerrainSectionKeys, "pendingTerrainSectionKeys");
        requireRevisionCoverage(pendingTerrainSectionRevisions, pendingTerrainSectionKeys, "pending terrain");
        requireSourceFlagCoverage(pendingTerrainSectionSourceFlags, pendingTerrainSectionKeys);
        Objects.requireNonNull(sharedFrameSectionKeys, "sharedFrameSectionKeys");
        requireRevisionCoverage(sharedFrameSectionRevisions, sharedFrameSectionKeys, "shared frame");
        Objects.requireNonNull(sceneReadiness, "sceneReadiness");
        if (!frameState.valid()) {
            reset();
            return RtScenePresentationGate.Decision.rejected(INVALID_FRAME_STATE_REASON, 0.0F);
        }

        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }

        SectionMeshCache.RenderableSectionsSnapshot renderableSections = null;
        long currentRenderableRevision = sectionMeshCache.knownRenderableSectionRevision();
        if (currentRenderableRevision != renderableSectionRevision || frozenEpoch.isEmpty()) {
            renderableSections = sectionMeshCache.snapshotKnownRenderableSections();
            renderableSectionRevision = renderableSections.revision();
        }
        if (!frozenEpoch.isEmpty()
                && renderableSections != null
                && !renderableSections.sectionKeys().containsAll(frozenEpoch)) {
            invalidateRemovedForegroundSections(renderableSections.sectionKeys());
        }
        if (frozenEpoch.isEmpty()) {
            if (hasPendingForegroundIngestion(frameState, pendingTerrainSectionKeys)) {
                return RtScenePresentationGate.Decision.rejected(
                        PENDING_FOREGROUND_SECTIONS_REASON,
                        0.0F
                );
            }
            freezeCurrentForegroundIfReady(frameState, sectionMeshCache);
            if (frozenEpoch.isEmpty()) {
                return RtScenePresentationGate.Decision.rejected(EMPTY_EPOCH_REASON, 0.0F);
            }
        }

        if (hasPendingFrozenWork(
                pendingTerrainSectionKeys,
                pendingTerrainSectionRevisions,
                pendingTerrainSectionSourceFlags,
                sharedFrameSectionRevisions
        )) {
            return RtScenePresentationGate.Decision.rejected(
                    PENDING_FOREGROUND_SECTIONS_REASON,
                    sharedCoverage(sharedFrameSectionKeys)
            );
        }

        return evaluateFrozenEpoch(sharedFrameSectionKeys, sceneReadiness);
    }

    synchronized RtScenePresentationGate.Decision evaluateForTest(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys,
            RtSceneReadiness sceneReadiness
    ) {
        return evaluateSectionSets(frameState, renderableSectionKeys, sharedFrameSectionKeys, sceneReadiness);
    }

    synchronized RtScenePresentationGate.Decision evaluateForTest(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> pendingTerrainSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys,
            RtSceneReadiness sceneReadiness,
            int renderDistanceSections
    ) {
        if (renderDistanceSections <= 0) {
            throw new IllegalArgumentException("renderDistanceSections must be positive");
        }
        this.renderDistanceSections = renderDistanceSections;
        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }
        if (frozenEpoch.isEmpty()
                && !loadingCandidateObserved
                && hasPendingForegroundIngestion(frameState, pendingTerrainSectionKeys)) {
            return RtScenePresentationGate.Decision.rejected(PENDING_FOREGROUND_SECTIONS_REASON, 0.0F);
        }
        RtScenePresentationGate.Decision decision = evaluateSectionSets(
                frameState,
                renderableSectionKeys,
                sharedFrameSectionKeys,
                sceneReadiness
        );
        if (!decision.accepted()) {
            return decision;
        }
        return hasPendingFrozenWork(pendingTerrainSectionKeys)
                ? RtScenePresentationGate.Decision.rejected(PENDING_FOREGROUND_SECTIONS_REASON, 1.0F)
                : decision;
    }

    synchronized RtScenePresentationGate.Decision evaluateCompletedFrame(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache,
            RtCore.SharedFrameState sharedFrameState,
            RtSceneReadiness sceneReadiness
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        Objects.requireNonNull(sharedFrameState, "sharedFrameState");
        Objects.requireNonNull(sceneReadiness, "sceneReadiness");
        lastCommittedFrontDiagnostic = CommittedFrontDiagnostic.unavailable();
        if (!frameState.valid()) {
            return RtScenePresentationGate.Decision.rejected(INVALID_FRAME_STATE_REASON, 0.0F);
        }
        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }
        SectionMeshCache.RenderableSectionsSnapshot renderableSections =
                sectionMeshCache.snapshotKnownRenderableSections();
        renderableSectionRevision = renderableSections.revision();
        if (!committedFrontSectionKeys.isEmpty()) {
            return evaluateCommittedFront(
                    renderableSections.sectionKeys(),
                    sharedFrameState,
                    sceneReadiness
            );
        }
        if (!frozenEpoch.isEmpty() && !renderableSections.sectionKeys().containsAll(frozenEpoch)) {
            invalidateRemovedForegroundSections(renderableSections.sectionKeys());
        }
        if (frozenEpoch.isEmpty()) {
            freezeCurrentForegroundIfReady(frameState, sectionMeshCache);
        }
        if (authoritativeVisibleSectionKeys.isEmpty()) {
            return RtScenePresentationGate.Decision.rejected(EMPTY_EPOCH_REASON, 0.0F);
        }
        return evaluateFrozenEpoch(sharedFrameState.sectionKeys(), sceneReadiness);
    }

    synchronized RtScenePresentationGate.Decision evaluatePresentationFrame(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache,
            Set<SectionKey> pendingTerrainSectionKeys,
            Map<SectionKey, Long> pendingTerrainSectionRevisions,
            RtCore.SharedFrameState sharedFrameState,
            RtSceneReadiness sceneReadiness
    ) {
        return evaluatePresentationFrame(
                frameState,
                sectionMeshCache,
                pendingTerrainSectionKeys,
                pendingTerrainSectionRevisions,
                directContentFlags(pendingTerrainSectionKeys),
                sharedFrameState,
                sceneReadiness
        );
    }

    synchronized RtScenePresentationGate.Decision evaluatePresentationFrame(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache,
            Set<SectionKey> pendingTerrainSectionKeys,
            Map<SectionKey, Long> pendingTerrainSectionRevisions,
            Map<SectionKey, Integer> pendingTerrainSectionSourceFlags,
            RtCore.SharedFrameState sharedFrameState,
            RtSceneReadiness sceneReadiness
    ) {
        Objects.requireNonNull(sharedFrameState, "sharedFrameState");
        lastCommittedFrontDiagnostic = CommittedFrontDiagnostic.unavailable();
        if (!committedFrontSectionKeys.isEmpty()) {
            return evaluateCompletedFrame(frameState, sectionMeshCache, sharedFrameState, sceneReadiness);
        }
        /*
         * Packet-resident generations are dispatched before the first frustum
         * so AS construction overlaps vanilla terrain compilation. They are
         * never visual authority: only LevelExtractor's complete visible
         * publication may authorize the first main-world replacement. Vanilla
         * mesh compilation is deliberately irrelevant to RT-owned geometry.
         */
        if (authoritativeVisibleSectionKeys.isEmpty()) {
            return RtScenePresentationGate.Decision.rejected(EMPTY_EPOCH_REASON, 0.0F);
        }
        return evaluate(
                frameState,
                sectionMeshCache,
                pendingTerrainSectionKeys,
                pendingTerrainSectionRevisions,
                pendingTerrainSectionSourceFlags,
                sharedFrameState.sectionKeys(),
                sharedFrameState.sectionContentRevisions(),
                sceneReadiness
        );
    }

    synchronized RtScenePresentationGate.Decision evaluatePresentationFrame(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache,
            Set<SectionKey> pendingTerrainSectionKeys,
            RtCore.SharedFrameState sharedFrameState,
            RtSceneReadiness sceneReadiness
    ) {
        return evaluatePresentationFrame(
                frameState,
                sectionMeshCache,
                pendingTerrainSectionKeys,
                nextRevisions(pendingTerrainSectionKeys),
                directContentFlags(pendingTerrainSectionKeys),
                sharedFrameState,
                sceneReadiness
        );
    }

    synchronized RtScenePresentationGate.Decision evaluateCompletedFrameForTest(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys,
            RtSceneReadiness sceneReadiness
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(renderableSectionKeys, "renderableSectionKeys");
        Objects.requireNonNull(sharedFrameSectionKeys, "sharedFrameSectionKeys");
        Objects.requireNonNull(sceneReadiness, "sceneReadiness");
        if (!frameState.valid()) {
            return RtScenePresentationGate.Decision.rejected(INVALID_FRAME_STATE_REASON, 0.0F);
        }
        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }
        if (!committedFrontSectionKeys.isEmpty()) {
            return evaluateCommittedFront(
                    renderableSectionKeys,
                    new RtCore.SharedFrameState(0L, sharedFrameSectionKeys),
                    sceneReadiness
            );
        }
        return evaluateSectionSets(frameState, renderableSectionKeys, sharedFrameSectionKeys, sceneReadiness);
    }

    synchronized RtScenePresentationGate.Decision evaluateCompletedFrameGenerationForTest(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            RtCore.SharedFrameState sharedFrameState,
            RtSceneReadiness sceneReadiness
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(renderableSectionKeys, "renderableSectionKeys");
        Objects.requireNonNull(sharedFrameState, "sharedFrameState");
        Objects.requireNonNull(sceneReadiness, "sceneReadiness");
        if (!frameState.valid()) {
            return RtScenePresentationGate.Decision.rejected(INVALID_FRAME_STATE_REASON, 0.0F);
        }
        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }
        if (!committedFrontSectionKeys.isEmpty()) {
            return evaluateCommittedFront(renderableSectionKeys, sharedFrameState, sceneReadiness);
        }
        if (sharedFrameState.viewState().authoritative()) {
            frozenEpoch = Set.copyOf(sharedFrameState.viewState().visibleSectionKeys());
            return evaluateFrozenEpoch(sharedFrameState.sectionKeys(), sceneReadiness);
        }
        return evaluateSectionSets(
                frameState,
                renderableSectionKeys,
                sharedFrameState.sectionKeys(),
                sceneReadiness
        );
    }

    synchronized void commitPresentedFrame(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache,
            RtCore.SharedFrameState sharedFrameState
    ) {
        Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        commitPresentedFrame(
                frameState,
                sectionMeshCache.snapshotKnownRenderableSections().sectionKeys(),
                sharedFrameState
        );
    }

    synchronized void commitPresentedFrameForTest(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys
    ) {
        commitPresentedFrame(
                frameState,
                renderableSectionKeys,
                new RtCore.SharedFrameState(0L, sharedFrameSectionKeys)
        );
    }

    synchronized void commitPresentedFrameGenerationForTest(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            RtCore.SharedFrameState sharedFrameState
    ) {
        commitPresentedFrame(frameState, renderableSectionKeys, sharedFrameState);
    }

    private RtScenePresentationGate.Decision evaluateSectionSets(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys,
            RtSceneReadiness sceneReadiness
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(renderableSectionKeys, "renderableSectionKeys");
        Objects.requireNonNull(sharedFrameSectionKeys, "sharedFrameSectionKeys");
        Objects.requireNonNull(sceneReadiness, "sceneReadiness");
        if (!frameState.valid()) {
            reset();
            return RtScenePresentationGate.Decision.rejected(INVALID_FRAME_STATE_REASON, 0.0F);
        }
        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }
        Set<SectionKey> renderableKeys = Set.copyOf(renderableSectionKeys);
        if (!frozenEpoch.isEmpty() && !renderableKeys.containsAll(frozenEpoch)) {
            invalidateRemovedForegroundSections(renderableKeys);
        }
        if (frozenEpoch.isEmpty()) {
            frozenEpoch = selectForegroundSections(frameState, renderableKeys, effectiveRenderDistance());
        }
        return evaluateFrozenEpoch(sharedFrameSectionKeys, sceneReadiness);
    }

    synchronized Set<SectionKey> frozenSectionKeys() {
        return frozenEpoch;
    }

    synchronized Set<SectionKey> committedFrontSectionKeys() {
        return committedFrontSectionKeys;
    }

    /**
     * The native TLAS scheduler must use the same immutable ownership set that
     * authorized the currently presented shared frame. Minecraft may continue
     * publishing successor visible sections, but those belong to streaming
     * work until a complete successor replaces this front atomically.
     */
    synchronized Set<SectionKey> nativeFrontSectionKeys() {
        return committedFrontSectionKeys.isEmpty() ? frozenEpoch : committedFrontSectionKeys;
    }

    /**
     * Returns the causal snapshot for the current presentation attempt. It is
     * intentionally in-memory; the smoke flight recorder decides when a hold
     * warrants emitting it so diagnostics never perturb normal frame pacing.
     */
    synchronized CommittedFrontDiagnostic committedFrontDiagnostic() {
        return lastCommittedFrontDiagnostic;
    }

    private float sharedCoverage(Set<SectionKey> sharedFrameSectionKeys) {
        if (frozenEpoch.isEmpty()) {
            return 0.0F;
        }
        int matchedSections = 0;
        for (SectionKey key : frozenEpoch) {
            if (sharedFrameSectionKeys.contains(key)) {
                matchedSections++;
            }
        }
        return matchedSections / (float) frozenEpoch.size();
    }

    private RtScenePresentationGate.Decision evaluateFrozenEpoch(
            Set<SectionKey> sharedFrameSectionKeys,
            RtSceneReadiness sceneReadiness
    ) {
        if (frozenEpoch.isEmpty()) {
            return RtScenePresentationGate.Decision.rejected(EMPTY_EPOCH_REASON, 0.0F);
        }
        if (!sceneReadiness.worldTlasReady()) {
            return RtScenePresentationGate.Decision.rejected(
                    RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON,
                    sharedCoverage(sharedFrameSectionKeys)
            );
        }
        if (!sceneReadiness.hasWorldInstances()) {
            return RtScenePresentationGate.Decision.rejected(
                    RtSceneReadiness.WORLD_TLAS_HAS_NO_WORLD_GEOMETRY_REASON,
                    sharedCoverage(sharedFrameSectionKeys)
            );
        }
        if (sceneReadiness.pendingRtDynamicBuild()) {
            return RtScenePresentationGate.Decision.rejected(
                    RtSceneReadiness.RT_DYNAMIC_BUILD_PENDING_REASON,
                    sharedCoverage(sharedFrameSectionKeys)
            );
        }
        float coverage = sharedCoverage(sharedFrameSectionKeys);
        if (!invalidatedSectionKeys.isEmpty()) {
            for (SectionKey key : invalidatedSectionKeys) {
                if (sharedFrameSectionKeys.contains(key)) {
                    return RtScenePresentationGate.Decision.rejected(MISSING_SHARED_SECTIONS_REASON, coverage);
                }
            }
            invalidatedSectionKeys = Set.of();
        }
        if (!sharedFrameSectionKeys.containsAll(frozenEpoch)) {
            return RtScenePresentationGate.Decision.rejected(MISSING_SHARED_SECTIONS_REASON, coverage);
        }
        return RtScenePresentationGate.Decision.accepted(READY_REASON, 1.0F);
    }

    private RtScenePresentationGate.Decision evaluateCommittedFront(
            Set<SectionKey> renderableSectionKeys,
            RtCore.SharedFrameState sharedFrameState,
            RtSceneReadiness sceneReadiness
    ) {
        Set<SectionKey> sharedFrameSectionKeys = sharedFrameState.sectionKeys();
        if (!sceneReadiness.worldTlasReady()) {
            return RtScenePresentationGate.Decision.rejected(
                    RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON,
                    committedCoverage(sharedFrameSectionKeys, renderableSectionKeys)
            );
        }
        if (!sceneReadiness.hasWorldInstances()) {
            return RtScenePresentationGate.Decision.rejected(
                    RtSceneReadiness.WORLD_TLAS_HAS_NO_WORLD_GEOMETRY_REASON,
                    committedCoverage(sharedFrameSectionKeys, renderableSectionKeys)
            );
        }
        Set<SectionKey> removedCommittedSections = new java.util.HashSet<>(committedFrontSectionKeys);
        removedCommittedSections.removeAll(renderableSectionKeys);
        if (!java.util.Collections.disjoint(sharedFrameSectionKeys, removedCommittedSections)) {
            return RtScenePresentationGate.Decision.rejected(
                    MISSING_SHARED_SECTIONS_REASON,
                    committedCoverage(sharedFrameSectionKeys, renderableSectionKeys)
            );
        }

        Set<SectionKey> survivingCommittedSections = new java.util.HashSet<>(committedFrontSectionKeys);
        survivingCommittedSections.retainAll(renderableSectionKeys);
        Set<SectionKey> requiredSections = requiredSectionsForCandidateGeneration(
                sharedFrameState.viewState(),
                renderableSectionKeys,
                survivingCommittedSections,
                sharedFrameSectionKeys
        );
        if (requiredSections == null) {
            rememberCommittedFrontDiagnostic(
                    "olderViewRevision",
                    renderableSectionKeys,
                    sharedFrameState,
                    survivingCommittedSections,
                    Set.of()
            );
            logCommittedReject(
                    "olderViewRevision",
                    sharedFrameState,
                    renderableSectionKeys,
                    survivingCommittedSections,
                    Set.of()
            );
            return RtScenePresentationGate.Decision.rejected(MISSING_SHARED_SECTIONS_REASON, 0.0F);
        }
        float coverage = coverageOf(requiredSections, sharedFrameSectionKeys);
        if (!sharedFrameSectionKeys.containsAll(requiredSections)) {
            Set<SectionKey> missingSections = new java.util.HashSet<>(requiredSections);
            missingSections.removeAll(sharedFrameSectionKeys);
            rememberCommittedFrontDiagnostic(
                    "missingRequiredSharedSections",
                    renderableSectionKeys,
                    sharedFrameState,
                    requiredSections,
                    missingSections
            );
            logCommittedReject(
                    "missingRequiredSharedSections",
                    sharedFrameState,
                    renderableSectionKeys,
                    requiredSections,
                    missingSections
            );
            return RtScenePresentationGate.Decision.rejected(MISSING_SHARED_SECTIONS_REASON, coverage);
        }
        if (!candidateGenerationHasPresentableCoverage(
                sharedFrameState.viewState(),
                renderableSectionKeys,
                sharedFrameSectionKeys
        )) {
            rememberCommittedFrontDiagnostic(
                    "candidateGenerationNoPresentableIntersection",
                    renderableSectionKeys,
                    sharedFrameState,
                    requiredSections,
                    Set.of()
            );
            logCommittedReject(
                    "candidateGenerationNoPresentableIntersection",
                    sharedFrameState,
                    renderableSectionKeys,
                    requiredSections,
                    Set.of()
            );
            return RtScenePresentationGate.Decision.rejected(MISSING_SHARED_SECTIONS_REASON, coverage);
        }
        return RtScenePresentationGate.Decision.accepted(READY_REASON, 1.0F);
    }

    private void rememberCommittedFrontDiagnostic(
            String edge,
            Set<SectionKey> renderableSectionKeys,
            RtCore.SharedFrameState sharedFrameState,
            Set<SectionKey> requiredSections,
            Set<SectionKey> missingSections
    ) {
        lastCommittedFrontDiagnostic = new CommittedFrontDiagnostic(
                edge,
                committedFrontViewRevision,
                sharedFrameState.viewState().revision(),
                committedFrontSectionKeys,
                requiredSections,
                missingSections,
                renderableSectionKeys,
                committedFrontSectionContentRevisions,
                sharedFrameState.sectionContentRevisions()
        );
    }

    /** Logs one structured record per distinct rejected committed generation. */
    private void logCommittedReject(
            String edge,
            RtCore.SharedFrameState sharedFrameState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> requiredSections,
            Set<SectionKey> missingSections
    ) {
        RendererViewState candidateViewState = sharedFrameState.viewState();
        Set<SectionKey> candidateVisibleSections = new java.util.HashSet<>(candidateViewState.visibleSectionKeys());
        Set<SectionKey> candidateMissingSections = new java.util.HashSet<>(candidateVisibleSections);
        candidateMissingSections.removeAll(sharedFrameState.sectionKeys());
        Set<SectionKey> candidateRenderableSections = new java.util.HashSet<>(candidateVisibleSections);
        candidateRenderableSections.retainAll(renderableSectionKeys);
        Set<SectionKey> candidateRenderableMissingSections = new java.util.HashSet<>(candidateRenderableSections);
        candidateRenderableMissingSections.removeAll(sharedFrameState.sectionKeys());
        long signature = keySetSignature(requiredSections);
        signature = signature * 31L + keySetSignature(missingSections);
        signature = signature * 31L + keySetSignature(candidateVisibleSections);
        signature = signature * 31L + keySetSignature(candidateMissingSections);
        signature = signature * 31L + keySetSignature(candidateRenderableSections);
        signature = signature * 31L + keySetSignature(candidateRenderableMissingSections);
        signature = signature * 31L + sharedFrameState.frameStateSequence();
        signature = signature * 31L + candidateViewState.revision();
        if (signature == lastCommittedRejectSignature) {
            return;
        }
        lastCommittedRejectSignature = signature;
        MCVulkanRT.LOGGER.warn(
                "rt foreground committed reject: T={}ms, edge={}, committedViewRevision={}, candidateViewRevision={}, candidateAuthoritative={}, sharedFrameSequence={}, committed={}, required={}, shared={}, missing={}, candidateVisible={}, candidateMissing={}, candidateRenderable={}, candidateRenderableMissing={}, committedFingerprint=0x{}, requiredFingerprint=0x{}, missingFingerprint=0x{}, candidateFingerprint=0x{}, candidateMissingFingerprint=0x{}, candidateRenderableFingerprint=0x{}, candidateRenderableMissingFingerprint=0x{}",
                RtTakeoverTimeline.elapsedMillis(),
                edge,
                committedFrontViewRevision,
                candidateViewState.revision(),
                candidateViewState.authoritative(),
                sharedFrameState.frameStateSequence(),
                committedFrontSectionKeys.size(),
                requiredSections.size(),
                sharedFrameState.sectionKeys().size(),
                missingSections.size(),
                candidateVisibleSections.size(),
                candidateMissingSections.size(),
                candidateRenderableSections.size(),
                candidateRenderableMissingSections.size(),
                Long.toUnsignedString(keyFingerprint(committedFrontSectionKeys), 16),
                Long.toUnsignedString(keyFingerprint(requiredSections), 16),
                Long.toUnsignedString(keyFingerprint(missingSections), 16),
                Long.toUnsignedString(keyFingerprint(candidateVisibleSections), 16),
                Long.toUnsignedString(keyFingerprint(candidateMissingSections), 16),
                Long.toUnsignedString(keyFingerprint(candidateRenderableSections), 16),
                Long.toUnsignedString(keyFingerprint(candidateRenderableMissingSections), 16)
        );
    }

    private Set<SectionKey> requiredSectionsForCandidateGeneration(
            RendererViewState candidateViewState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> survivingCommittedSections,
            Set<SectionKey> sharedFrameSectionKeys
    ) {
        if (!candidateViewState.authoritative()) {
            return survivingCommittedSections;
        }
        if (candidateViewState.revision() < committedFrontViewRevision) {
            return null;
        }
        Set<SectionKey> candidateVisibleSections = new java.util.HashSet<>(candidateViewState.visibleSectionKeys());
        candidateVisibleSections.retainAll(renderableSectionKeys);
        /*
         * A newer view can replace the current front only as one complete
         * generation. Until then it is successor streaming and the candidate
         * must at least retain every still-live section of the front currently
         * visible to the player. This prevents a partial new TLAS from being
         * committed merely because it overlaps the old front.
         */
        if (!candidateVisibleSections.isEmpty()
                && sharedFrameSectionKeys.containsAll(candidateVisibleSections)) {
            return Set.copyOf(candidateVisibleSections);
        }
        return Set.copyOf(survivingCommittedSections);
    }

    private static boolean candidateGenerationHasPresentableCoverage(
            RendererViewState candidateViewState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys
    ) {
        if (!candidateViewState.authoritative()) {
            return true;
        }
        Set<SectionKey> candidateVisibleSections = new java.util.HashSet<>(candidateViewState.visibleSectionKeys());
        candidateVisibleSections.retainAll(renderableSectionKeys);
        if (candidateVisibleSections.isEmpty()) {
            return false;
        }
        return !java.util.Collections.disjoint(candidateVisibleSections, sharedFrameSectionKeys);
    }

    private float committedCoverage(
            Set<SectionKey> sharedFrameSectionKeys,
            Set<SectionKey> renderableSectionKeys
    ) {
        Set<SectionKey> survivingCommittedSections = new java.util.HashSet<>(committedFrontSectionKeys);
        survivingCommittedSections.retainAll(renderableSectionKeys);
        return coverageOf(survivingCommittedSections, sharedFrameSectionKeys);
    }

    private static float coverageOf(Set<SectionKey> requiredSectionKeys, Set<SectionKey> availableSectionKeys) {
        if (requiredSectionKeys.isEmpty()) {
            return 1.0F;
        }
        int matchedSections = 0;
        for (SectionKey key : requiredSectionKeys) {
            if (availableSectionKeys.contains(key)) {
                matchedSections++;
            }
        }
        return matchedSections / (float) requiredSectionKeys.size();
    }

    private void commitPresentedFrame(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            RtCore.SharedFrameState sharedFrameState
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(renderableSectionKeys, "renderableSectionKeys");
        Objects.requireNonNull(sharedFrameState, "sharedFrameState");
        if (!frameState.valid()) {
            throw new IllegalArgumentException("frameState must be valid");
        }
        CameraSection currentCameraSection = CameraSection.from(frameState);
        if (!currentCameraSection.equals(cameraSection)) {
            resetForCamera(currentCameraSection);
        }

        Set<SectionKey> sharedFrameSectionKeys = sharedFrameState.sectionKeys();
        RendererViewState candidateViewState = sharedFrameState.viewState();
        Set<SectionKey> currentForeground;
        Set<SectionKey> committedCoverage;
        if (committedFrontSectionKeys.isEmpty()) {
            /*
             * Initial takeover was authorized against frozenEpoch. The native
             * view may already include later streaming visibility, but requiring
             * that larger set here would make commit stricter than the gate that
             * just authorized presentation. Later authoritative generations use
             * the full-view branch below and still cannot regress to sparse data.
             */
            currentForeground = new java.util.HashSet<>(frozenEpoch);
            currentForeground.retainAll(renderableSectionKeys);
            if (currentForeground.isEmpty() || !sharedFrameSectionKeys.containsAll(currentForeground)) {
                throw new IllegalStateException(
                        "initial presented world frame must contain its complete frozen foreground epoch"
                );
            }
            committedCoverage = new java.util.HashSet<>(currentForeground);
            if (candidateViewState.authoritative()) {
                committedFrontViewRevision = candidateViewState.revision();
            }
        } else if (candidateViewState.authoritative()
                && candidateViewState.revision() >= committedFrontViewRevision
                && successorGenerationComplete(
                        candidateViewState,
                        renderableSectionKeys,
                        sharedFrameSectionKeys,
                        committedFrontSectionKeys
                )) {
            currentForeground = new java.util.HashSet<>(candidateViewState.visibleSectionKeys());
            currentForeground.retainAll(renderableSectionKeys);
            /*
             * evaluateCommittedFront validated this candidate against the
             * renderable snapshot belonging to the presented shared frame. The
             * cache may legitimately grow before this post-present bookkeeping
             * runs; retain only the candidate sections actually present in that
             * authorized frame and let the next view generation converge the
             * newly streamed sections.
             */
            committedCoverage = new java.util.HashSet<>(currentForeground);
            committedCoverage.retainAll(sharedFrameSectionKeys);
            committedFrontViewRevision = candidateViewState.revision();
        } else {
            currentForeground = selectForegroundSections(
                    frameState,
                    Set.copyOf(renderableSectionKeys),
                    effectiveRenderDistance()
            );
            committedCoverage = new java.util.HashSet<>(committedFrontSectionKeys);
            committedCoverage.retainAll(renderableSectionKeys);
            committedCoverage.retainAll(sharedFrameSectionKeys);
            for (SectionKey key : currentForeground) {
                if (sharedFrameSectionKeys.contains(key)) {
                    committedCoverage.add(key);
                }
            }
        }
        if (committedCoverage.isEmpty()) {
            throw new IllegalStateException("presented world frame must retain foreground section coverage");
        }
        committedFrontSectionKeys = Set.copyOf(committedCoverage);
        committedFrontSectionContentRevisions = revisionsFor(
                committedFrontSectionKeys,
                sharedFrameState.sectionContentRevisions()
        );
    }

    private static boolean successorGenerationComplete(
            RendererViewState candidateViewState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys,
            Set<SectionKey> committedSections
    ) {
        Set<SectionKey> candidateRenderable = new java.util.HashSet<>(candidateViewState.visibleSectionKeys());
        candidateRenderable.retainAll(renderableSectionKeys);
        return !candidateRenderable.isEmpty()
                && sharedFrameSectionKeys.containsAll(candidateRenderable);
    }

    private static Map<SectionKey, Long> revisionsFor(
            Set<SectionKey> sectionKeys,
            Map<SectionKey, Long> sourceRevisions
    ) {
        Map<SectionKey, Long> revisions = new java.util.LinkedHashMap<>();
        for (SectionKey key : sectionKeys) {
            revisions.put(key, sourceRevisions.getOrDefault(key, Long.MIN_VALUE));
        }
        return Map.copyOf(revisions);
    }

    private Set<SectionKey> selectForegroundSections(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            int renderDistanceSections
    ) {
        if (renderDistanceSections <= 0) {
            throw new IllegalArgumentException("renderDistanceSections must be positive");
        }
        Set<SectionKey> visibleSelection = selectObservedVisibleSections(
                frameState,
                renderableSectionKeys,
                renderDistanceSections
        );
        if (!visibleSelection.isEmpty()) {
            return visibleSelection;
        }
        CameraSection camera = CameraSection.from(frameState);
        Set<SectionKey> selected = new java.util.HashSet<>();
        for (SectionKey key : renderableSectionKeys) {
            long deltaX = Math.abs((long) key.x() - camera.x());
            long deltaZ = Math.abs((long) key.z() - camera.z());
            if (deltaX <= renderDistanceSections && deltaZ <= renderDistanceSections) {
                selected.add(key);
            }
        }
        return Set.copyOf(selected);
    }

    private Set<SectionKey> selectObservedVisibleSections(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            int renderDistanceSections
    ) {
        if (authoritativeVisibleSectionKeys.isEmpty()) {
            return Set.of();
        }
        CameraSection camera = CameraSection.from(frameState);
        java.util.LinkedHashSet<SectionKey> selected = new java.util.LinkedHashSet<>();
        List<SectionKey> prioritizedVisibleSections = new java.util.ArrayList<>(authoritativeVisibleSectionKeys);
        prioritizedVisibleSections.sort(java.util.Comparator
                .comparingLong((SectionKey key) -> sectionDistanceSquared(key, camera))
                .thenComparingInt(SectionKey::x)
                .thenComparingInt(SectionKey::y)
                .thenComparingInt(SectionKey::z));
        for (SectionKey key : prioritizedVisibleSections) {
            long deltaX = Math.abs((long) key.x() - camera.x());
            long deltaZ = Math.abs((long) key.z() - camera.z());
            if (deltaX > renderDistanceSections
                    || deltaZ > renderDistanceSections
                    || !renderableSectionKeys.contains(key)) {
                continue;
            }
            selected.add(key);
        }
        return Set.copyOf(selected);
    }

    private static Set<SectionKey> selectCameraLocalSections(
            RendererFrameState frameState,
            Set<SectionKey> sectionKeys,
            int renderDistanceSections
    ) {
        CameraSection camera = CameraSection.from(frameState);
        java.util.LinkedHashSet<SectionKey> selected = new java.util.LinkedHashSet<>();
        sectionKeys.stream()
                .sorted(java.util.Comparator
                        .comparingLong((SectionKey key) -> sectionDistanceSquared(key, camera))
                        .thenComparingInt(SectionKey::x)
                        .thenComparingInt(SectionKey::y)
                        .thenComparingInt(SectionKey::z))
                .filter(key -> Math.abs((long) key.x() - camera.x()) <= renderDistanceSections)
                .filter(key -> Math.abs((long) key.z() - camera.z()) <= renderDistanceSections)
                .forEach(selected::add);
        return Set.copyOf(selected);
    }

    private void reconcileAuthoritativeVisibleGeneration() {
        if (authoritativeVisibleSectionKeys.isEmpty()) {
            return;
        }
        /*
         * Minecraft keeps publishing extra visible sections after its
         * player-section callback has closed LevelLoadingScreen. A committed
         * RT front is a descriptor/TLAS generation, not a mutable alias for
         * that ever-growing set. UE's cached RT instances follow the same
         * rule: update/build successor work independently while the bound
         * generation remains usable until its replacement is complete.
         *
         * Rewriting frozenEpoch here after presentation made every successor
         * stream retroactively invalidate the complete frame that authorized
         * ACTIVE, eventually forcing a stale visual hold. Keep the current
         * front stable; the shared-frame candidate path atomically advances it
         * only after a complete successor generation exists.
         */
        if (!committedFrontSectionKeys.isEmpty()) {
            MCVulkanRT.LOGGER.info(
                    "rt foreground input: T={}ms, edge=successorStreamingRetained, committed={}, frozen={}, incomingVisible={}, committedViewRevision={}, incomingFingerprint=0x{}",
                    RtTakeoverTimeline.elapsedMillis(),
                    committedFrontSectionKeys.size(),
                    frozenEpoch.size(),
                    authoritativeVisibleSectionKeys.size(),
                    committedFrontViewRevision,
                    Long.toUnsignedString(keyFingerprint(authoritativeVisibleSectionKeys), 16)
            );
            return;
        }
        if (!frozenEpoch.isEmpty() && authoritativeVisibleSectionKeys.containsAll(frozenEpoch)) {
            MCVulkanRT.LOGGER.info(
                    "rt foreground input: T={}ms, edge=successorStreamingRetained, committed=0, frozen={}, incomingVisible={}, committedViewRevision=-1, incomingFingerprint=0x{}",
                    RtTakeoverTimeline.elapsedMillis(),
                    frozenEpoch.size(),
                    authoritativeVisibleSectionKeys.size(),
                    Long.toUnsignedString(keyFingerprint(authoritativeVisibleSectionKeys), 16)
            );
            return;
        }
        frozenEpoch = Set.copyOf(authoritativeVisibleSectionKeys);
        loadingCandidate = frozenEpoch;
        loadingCandidateObserved = true;
        invalidatedSectionKeys = Set.of();
        MCVulkanRT.LOGGER.info(
                "rt foreground input: T={}ms, edge=rebased, source=authoritativeVisibleGeneration, sections={}, fingerprint=0x{}",
                RtTakeoverTimeline.elapsedMillis(),
                frozenEpoch.size(),
                Long.toUnsignedString(keyFingerprint(frozenEpoch), 16)
        );
    }

    private static long sectionDistanceSquared(SectionKey key, CameraSection camera) {
        long dx = (long) key.x() - camera.x();
        long dy = (long) key.y() - camera.y();
        long dz = (long) key.z() - camera.z();
        return dx * dx + dy * dy + dz * dz;
    }

    private static boolean hasForegroundSection(
            Set<SectionKey> sectionKeys,
            RendererFrameState frameState,
            int renderDistanceSections
    ) {
        Objects.requireNonNull(sectionKeys, "sectionKeys");
        CameraSection camera = CameraSection.from(frameState);
        for (SectionKey key : sectionKeys) {
            long deltaX = Math.abs((long) key.x() - camera.x());
            long deltaZ = Math.abs((long) key.z() - camera.z());
            if (deltaX <= renderDistanceSections && deltaZ <= renderDistanceSections) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasForegroundChunk(
            Set<ChunkKey> chunkKeys,
            RendererFrameState frameState,
            int renderDistanceSections
    ) {
        Objects.requireNonNull(chunkKeys, "chunkKeys");
        CameraSection camera = CameraSection.from(frameState);
        for (ChunkKey key : chunkKeys) {
            long deltaX = Math.abs((long) key.x() - camera.x());
            long deltaZ = Math.abs((long) key.z() - camera.z());
            if (deltaX <= renderDistanceSections && deltaZ <= renderDistanceSections) {
                return true;
            }
        }
        return false;
    }

    private void freezeCurrentForegroundIfReady(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache
    ) {
        if (!frozenEpoch.isEmpty()) {
            return;
        }
        SectionMeshCache.RenderableSectionsSnapshot renderableSections =
                sectionMeshCache.snapshotKnownRenderableSections();
        renderableSectionRevision = renderableSections.revision();
        Set<SectionKey> renderableKeys = renderableSections.sectionKeys();
        if (loadingCandidateObserved && !loadingCandidate.isEmpty()) {
            frozenEpoch = loadingCandidate;
            logFrozenFallback("loadingCandidateGeneration");
            return;
        }
        frozenEpoch = selectForegroundSections(frameState, renderableKeys, effectiveRenderDistance());
        logFrozenFallback("currentRenderableSelection");
    }

    private void logCandidateEdge(
            String edge,
            boolean loadingScreenActive,
            int renderableSections,
            Set<SectionKey> candidate,
            int pendingTerrainSections
    ) {
        long signature = keySetSignature(candidate);
        signature = signature * 31L + renderableSections;
        signature = signature * 31L + visibleSectionKeys.size();
        signature = signature * 31L + pendingBridgeChunkKeys.size();
        signature = signature * 31L + pendingBridgeSectionKeys.size();
        signature = signature * 31L + pendingTerrainSections;
        if (signature == lastCandidateLogSignature) {
            return;
        }
        lastCandidateLogSignature = signature;
        MCVulkanRT.LOGGER.info(
                "rt foreground input: T={}ms, edge={}, loading={}, mcVisible={}, renderable={}, candidate={}, candidateFingerprint=0x{}, pendingBridgeChunks={}, pendingBridgeSections={}, pendingTerrainSections={}, candidateObserved={}, frozenSections={}",
                RtTakeoverTimeline.elapsedMillis(),
                edge,
                loadingScreenActive,
                visibleSectionKeys.size(),
                renderableSections,
                candidate.size(),
                Long.toUnsignedString(keyFingerprint(candidate), 16),
                pendingBridgeChunkKeys.size(),
                pendingBridgeSectionKeys.size(),
                pendingTerrainSections,
                loadingCandidateObserved,
                frozenEpoch.size()
        );
    }

    private void logFrozenFallback(String source) {
        if (frozenEpoch.isEmpty()) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt foreground input: T={}ms, edge=frozen, source={}, sections={}, fingerprint=0x{}",
                RtTakeoverTimeline.elapsedMillis(),
                source,
                frozenEpoch.size(),
                Long.toUnsignedString(keyFingerprint(frozenEpoch), 16)
        );
    }

    private static long keySetSignature(Iterable<SectionKey> keys) {
        long fingerprint = keyFingerprint(keys);
        int count = 0;
        for (SectionKey ignored : keys) {
            count++;
        }
        return fingerprint ^ Integer.toUnsignedLong(count) * 0x9E3779B185EBCA87L;
    }

    private static long keyFingerprint(Iterable<SectionKey> keys) {
        long fingerprint = 0L;
        for (SectionKey key : keys) {
            long value = Integer.toUnsignedLong(key.x()) * 0x9E3779B185EBCA87L;
            value ^= Integer.toUnsignedLong(key.y()) * 0xC2B2AE3D27D4EB4FL;
            value ^= Integer.toUnsignedLong(key.z()) * 0x165667B19E3779F9L;
            value ^= value >>> 30;
            value *= 0xBF58476D1CE4E5B9L;
            value ^= value >>> 27;
            value *= 0x94D049BB133111EBL;
            fingerprint ^= value ^ value >>> 31;
        }
        return fingerprint;
    }

    private boolean hasPendingFrozenWork(Set<SectionKey> pendingTerrainSectionKeys) {
        return hasPendingFrozenWork(
                pendingTerrainSectionKeys,
                zeroRevisions(pendingTerrainSectionKeys),
                directContentFlags(pendingTerrainSectionKeys),
                Map.of()
        );
    }

    /**
     * A queued successor generation only blocks the initial handoff when it
     * replaces a section in the frozen front that the candidate frame does not
     * already represent. Background streaming remains concurrent with the
     * immutable descriptor/TLAS generation used by the candidate frame.
     */
    private boolean hasPendingFrozenWork(
            Set<SectionKey> pendingTerrainSectionKeys,
            Map<SectionKey, Long> pendingTerrainSectionRevisions,
            Map<SectionKey, Integer> pendingTerrainSectionSourceFlags,
            Map<SectionKey, Long> sharedFrameSectionRevisions
    ) {
        if (frozenEpoch.isEmpty()) {
            return false;
        }
        if (!java.util.Collections.disjoint(frozenEpoch, pendingBridgeSectionKeys)) {
            return true;
        }
        for (SectionKey key : frozenEpoch) {
            if (!pendingTerrainSectionKeys.contains(key)) {
                continue;
            }
            long pendingRevision = pendingTerrainSectionRevisions.getOrDefault(key, Long.MAX_VALUE);
            long frameRevision = sharedFrameSectionRevisions.getOrDefault(key, Long.MIN_VALUE);
            if (pendingRevision > frameRevision) {
                int sourceFlags = pendingTerrainSectionSourceFlags.getOrDefault(
                        key,
                        SceneUpdateBatch.SOURCE_DIRECT_CONTENT
                );
                if (frameRevision >= 0L && pureNeighborSuccessor(sourceFlags)) {
                    continue;
                }
                logPendingFrozenDiagnostic(
                        key,
                        pendingRevision,
                        frameRevision,
                        pendingTerrainSectionRevisions,
                        sharedFrameSectionRevisions
                );
                return true;
            }
        }
        return false;
    }

    private static boolean pureNeighborSuccessor(int sourceFlags) {
        int unsafeSources = SceneUpdateBatch.SOURCE_BLOCK_MUTATION
                | SceneUpdateBatch.SOURCE_SECTION_REMOVAL
                | SceneUpdateBatch.SOURCE_FULL_RESYNC
                | SceneUpdateBatch.SOURCE_DIRECT_CONTENT;
        return (sourceFlags & SceneUpdateBatch.SOURCE_NEIGHBOR_DEPENDENCY) != 0
                && (sourceFlags & unsafeSources) == 0;
    }

    private void logPendingFrozenDiagnostic(
            SectionKey firstBlockingKey,
            long firstPendingRevision,
            long firstFrameRevision,
            Map<SectionKey, Long> pendingTerrainSectionRevisions,
            Map<SectionKey, Long> sharedFrameSectionRevisions
    ) {
        long signature = firstBlockingKey.hashCode();
        signature = signature * 31L + firstPendingRevision;
        signature = signature * 31L + firstFrameRevision;
        signature = signature * 31L + pendingTerrainSectionRevisions.size();
        signature = signature * 31L + sharedFrameSectionRevisions.size();
        if (signature == lastPendingFrozenDiagnosticSignature) {
            return;
        }
        lastPendingFrozenDiagnosticSignature = signature;
        StringBuilder overlap = new StringBuilder();
        int count = 0;
        for (SectionKey key : frozenEpoch) {
            Long pending = pendingTerrainSectionRevisions.get(key);
            if (pending == null) {
                continue;
            }
            if (count++ > 0) {
                overlap.append(';');
            }
            overlap.append(key)
                    .append("{pending=").append(pending)
                    .append(",frame=").append(sharedFrameSectionRevisions.getOrDefault(key, Long.MIN_VALUE))
                    .append('}');
        }
        MCVulkanRT.LOGGER.info(
                "rt foreground pending frozen diagnostic: T={}ms, firstBlocking={}, pendingRevision={}, sharedFrameRevision={}, overlapCount={}, overlap={}",
                RtTakeoverTimeline.elapsedMillis(),
                firstBlockingKey,
                firstPendingRevision,
                firstFrameRevision,
                count,
                overlap
        );
    }

    private static Map<SectionKey, Long> zeroRevisions(Set<SectionKey> keys) {
        Map<SectionKey, Long> revisions = new java.util.LinkedHashMap<>();
        for (SectionKey key : keys) {
            revisions.put(key, 0L);
        }
        return Map.copyOf(revisions);
    }

    private static Map<SectionKey, Long> nextRevisions(Set<SectionKey> keys) {
        Map<SectionKey, Long> revisions = new java.util.LinkedHashMap<>();
        for (SectionKey key : keys) {
            revisions.put(key, 1L);
        }
        return Map.copyOf(revisions);
    }

    private static Map<SectionKey, Integer> directContentFlags(Set<SectionKey> keys) {
        Map<SectionKey, Integer> flags = new java.util.LinkedHashMap<>();
        for (SectionKey key : keys) {
            flags.put(key, SceneUpdateBatch.SOURCE_DIRECT_CONTENT);
        }
        return Map.copyOf(flags);
    }

    private static void requireSourceFlagCoverage(
            Map<SectionKey, Integer> sourceFlags,
            Set<SectionKey> pendingKeys
    ) {
        Objects.requireNonNull(sourceFlags, "pending terrain source flags");
        if (!pendingKeys.containsAll(sourceFlags.keySet())) {
            throw new IllegalArgumentException("pending terrain source flags require matching pending keys");
        }
    }

    private static Set<SectionKey> pendingSuccessorOverlap(
            Set<SectionKey> candidate,
            Map<SectionKey, Long> completedRevisions,
            Map<SectionKey, Long> pendingRevisions
    ) {
        if (candidate.isEmpty() || pendingRevisions.isEmpty()) {
            return Set.of();
        }
        java.util.LinkedHashSet<SectionKey> overlap = new java.util.LinkedHashSet<>();
        for (SectionKey key : candidate) {
            Long pendingRevision = pendingRevisions.get(key);
            Long completedRevision = completedRevisions.get(key);
            if (pendingRevision != null && completedRevision != null && pendingRevision >= completedRevision) {
                overlap.add(key);
            }
        }
        return Set.copyOf(overlap);
    }

    private static void requireNonNegativeRevisions(Map<SectionKey, Long> revisions, String description) {
        for (Map.Entry<SectionKey, Long> entry : revisions.entrySet()) {
            Objects.requireNonNull(entry.getKey(), description + " key");
            Long revision = Objects.requireNonNull(entry.getValue(), description + " revision");
            if (revision < 0L) {
                throw new IllegalArgumentException(description + " revisions must be non-negative");
            }
        }
    }

    private static void requireRevisionCoverage(
            Map<SectionKey, Long> revisions,
            Set<SectionKey> keys,
            String description
    ) {
        if (!Objects.requireNonNull(revisions, description + " revisions").keySet().equals(keys)) {
            throw new IllegalArgumentException(description + " revision keys must exactly cover section keys");
        }
        for (long revision : revisions.values()) {
            if (revision < 0L) {
                throw new IllegalArgumentException(description + " revisions must be non-negative");
            }
        }
    }

    private boolean hasPendingForegroundIngestion(
            RendererFrameState frameState,
            Set<SectionKey> pendingTerrainSectionKeys
    ) {
        if (!visibleSectionKeys.isEmpty()) {
            Set<SectionKey> visibleKeys = Set.copyOf(visibleSectionKeys);
            if (!java.util.Collections.disjoint(visibleKeys, pendingBridgeSectionKeys)
                    || !java.util.Collections.disjoint(visibleKeys, pendingTerrainSectionKeys)) {
                return true;
            }
            Set<ChunkKey> visibleChunks = new java.util.HashSet<>();
            for (SectionKey visibleKey : visibleKeys) {
                visibleChunks.add(visibleKey.chunkKey());
            }
            if (!java.util.Collections.disjoint(visibleChunks, pendingBridgeChunkKeys)) {
                return true;
            }
        }
        int renderDistance = effectiveRenderDistance();
        return hasForegroundChunk(pendingBridgeChunkKeys, frameState, renderDistance)
                || hasForegroundSection(pendingBridgeSectionKeys, frameState, renderDistance)
                || hasForegroundSection(pendingTerrainSectionKeys, frameState, renderDistance);
    }

    private int effectiveRenderDistance() {
        return renderDistanceSections > 0 ? renderDistanceSections : 1;
    }

    private void resetForCamera(CameraSection currentCameraSection) {
        cameraSection = Objects.requireNonNull(currentCameraSection, "currentCameraSection");
        visibleSectionsCamera = null;
        visibleSectionKeys = List.of();
        authoritativeVisibleSectionKeys = Set.of();
        if (frozenEpoch.isEmpty()) {
            resetHandoff();
        } else {
            pendingBridgeChunkKeys = Set.of();
            pendingBridgeSectionKeys = Set.of();
        }
    }

    private void resetHandoff() {
        loadingCandidate = Set.of();
        frozenEpoch = Set.of();
        completedBootstrapRenderableRevisions.clear();
        invalidatedSectionKeys = Set.of();
        loadingCandidateObserved = false;
        renderableSectionRevision = -1L;
        lastCandidateLogSignature = Long.MIN_VALUE;
        lastBootstrapGenerationDiagnosticSignature = Long.MIN_VALUE;
        lastCommittedRejectSignature = Long.MIN_VALUE;
        lastPendingFrozenDiagnosticSignature = Long.MIN_VALUE;
    }

    private void logBootstrapGenerationRejected(
            Set<SectionKey> candidate,
            Set<SectionKey> pendingTerrainOverlap,
            Set<SectionKey> pendingBridgeOverlap
    ) {
        long signature = keyFingerprint(candidate);
        signature = signature * 31L + keyFingerprint(pendingTerrainOverlap);
        signature = signature * 31L + keyFingerprint(pendingBridgeOverlap);
        if (signature == lastBootstrapGenerationDiagnosticSignature) {
            return;
        }
        lastBootstrapGenerationDiagnosticSignature = signature;
        MCVulkanRT.LOGGER.info(
                "rt foreground input: T={}ms, edge=bootstrapGenerationRejected, candidate={}, candidateFingerprint=0x{}, pendingTerrainOverlap={}, pendingTerrainFingerprint=0x{}, pendingBridgeOverlap={}, pendingBridgeFingerprint=0x{}",
                RtTakeoverTimeline.elapsedMillis(),
                candidate.size(),
                Long.toUnsignedString(keyFingerprint(candidate), 16),
                pendingTerrainOverlap.size(),
                Long.toUnsignedString(keyFingerprint(pendingTerrainOverlap), 16),
                pendingBridgeOverlap.size(),
                Long.toUnsignedString(keyFingerprint(pendingBridgeOverlap), 16)
        );
    }

    private static Set<SectionKey> intersection(Set<SectionKey> left, Set<SectionKey> right) {
        if (left.isEmpty() || right.isEmpty()) {
            return Set.of();
        }
        java.util.HashSet<SectionKey> overlap = new java.util.HashSet<>(left);
        overlap.retainAll(right);
        return Set.copyOf(overlap);
    }

    private void invalidateRemovedForegroundSections(Set<SectionKey> renderableSectionKeys) {
        Set<SectionKey> removedKeys = new java.util.HashSet<>(frozenEpoch);
        removedKeys.removeAll(renderableSectionKeys);
        invalidatedSectionKeys = Set.copyOf(removedKeys);
        frozenEpoch = Set.of();
    }

    synchronized void reset() {
        cameraSection = null;
        visibleSectionsCamera = null;
        visibleSectionKeys = List.of();
        authoritativeVisibleSectionKeys = Set.of();
        resetHandoff();
        renderDistanceSections = 0;
        pendingBridgeChunkKeys = Set.of();
        pendingBridgeSectionKeys = Set.of();
        committedFrontSectionKeys = Set.of();
        committedFrontSectionContentRevisions = Map.of();
        committedFrontViewRevision = -1L;
        lastCommittedFrontDiagnostic = CommittedFrontDiagnostic.unavailable();
    }

    /** Immutable cross-generation evidence captured only for a rejected front. */
    record CommittedFrontDiagnostic(
            String edge,
            long committedViewRevision,
            long candidateViewRevision,
            Set<SectionKey> committedSections,
            Set<SectionKey> requiredSections,
            Set<SectionKey> missingSections,
            Set<SectionKey> renderableSections,
            Map<SectionKey, Long> committedRevisions,
            Map<SectionKey, Long> sharedRevisions
    ) {
        private static final CommittedFrontDiagnostic UNAVAILABLE = new CommittedFrontDiagnostic(
                "", -1L, -1L, Set.of(), Set.of(), Set.of(), Set.of(), Map.of(), Map.of()
        );

        CommittedFrontDiagnostic {
            edge = Objects.requireNonNull(edge, "edge");
            committedSections = Set.copyOf(committedSections);
            requiredSections = Set.copyOf(requiredSections);
            missingSections = Set.copyOf(missingSections);
            renderableSections = Set.copyOf(renderableSections);
            committedRevisions = Map.copyOf(committedRevisions);
            sharedRevisions = Map.copyOf(sharedRevisions);
        }

        static CommittedFrontDiagnostic unavailable() {
            return UNAVAILABLE;
        }

        boolean available() {
            return !edge.isEmpty();
        }
    }

    private record CameraSection(int x, int y, int z) {
        static CameraSection from(RendererFrameState frameState) {
            return new CameraSection(
                    blockToSection(frameState.cameraX()),
                    blockToSection(frameState.cameraY()),
                    blockToSection(frameState.cameraZ())
            );
        }

        private static int blockToSection(double blockCoordinate) {
            double sectionCoordinate = Math.floor(blockCoordinate / SectionVoxelSnapshot.SECTION_SIZE);
            if (sectionCoordinate <= Integer.MIN_VALUE) {
                return Integer.MIN_VALUE;
            }
            if (sectionCoordinate >= Integer.MAX_VALUE) {
                return Integer.MAX_VALUE;
            }
            return (int) sectionCoordinate;
        }
    }
}
