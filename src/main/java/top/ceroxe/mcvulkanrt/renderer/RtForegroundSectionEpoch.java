package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Owns the finite section epoch that may take over Minecraft's world surface.
 *
 * <p>Minecraft's loading lifecycle waits for the player's section, while world
 * streaming beyond the camera continues indefinitely. Waiting for the global
 * renderer revision therefore turns presentation readiness into a moving target.
 * This gate freezes the renderable camera neighborhood observed at the handoff
 * boundary and proves that the completed GPU-shared frame was dispatched with
 * every section in that epoch. Distant streaming may advance later revisions,
 * but cannot silently enlarge or invalidate the already-complete foreground.</p>
 */
final class RtForegroundSectionEpoch {
    static final String READY_REASON = "foregroundSectionEpochReady";
    static final String INVALID_FRAME_STATE_REASON = "foregroundSectionEpochMissingFrameState";
    static final String EMPTY_EPOCH_REASON = "foregroundSectionEpochEmpty";
    static final String MISSING_SHARED_SECTIONS_REASON = "foregroundSectionEpochMissingSharedSections";
    static final String PENDING_FOREGROUND_SECTIONS_REASON = "foregroundSectionEpochPendingSections";

    private CameraSection cameraSection;
    private CameraSection visibleSectionsCamera;
    private List<SectionKey> visibleSectionKeys = List.of();
    private Set<SectionKey> loadingCandidate = Set.of();
    private Set<SectionKey> frozenEpoch = Set.of();
    private Set<SectionKey> invalidatedSectionKeys = Set.of();
    private Set<SectionKey> committedFrontSectionKeys = Set.of();
    private long committedFrontViewRevision = -1L;
    private boolean loadingCandidateObserved;
    private long renderableSectionRevision = -1L;
    private int renderDistanceSections;
    private Set<ChunkKey> pendingBridgeChunkKeys = Set.of();
    private Set<SectionKey> pendingBridgeSectionKeys = Set.of();

    synchronized void observeVisibleSections(
            RendererFrameState frameState,
            List<SectionKey> observedVisibleSectionKeys
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(observedVisibleSectionKeys, "observedVisibleSectionKeys");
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
        if (viewRelevanceChanged) {
            resetHandoff();
        }
        visibleSectionsCamera = currentCameraSection;
        visibleSectionKeys = List.copyOf(observedVisibleSectionKeys);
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
        if (loadingScreenActive) {
            SectionMeshCache.RenderableSectionsSnapshot renderableSections =
                    sectionMeshCache.snapshotKnownRenderableSections();
            renderableSectionRevision = renderableSections.revision();
            loadingCandidate = selectForegroundSections(
                    frameState,
                    renderableSections.sectionKeys(),
                    renderDistanceSections
            );
            loadingCandidateObserved = !loadingCandidate.isEmpty();
            frozenEpoch = Set.of();
            return;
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
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        Objects.requireNonNull(pendingTerrainSectionKeys, "pendingTerrainSectionKeys");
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
            if (!loadingCandidateObserved
                    && (hasForegroundChunk(pendingBridgeChunkKeys, frameState, effectiveRenderDistance())
                    || hasForegroundSection(pendingBridgeSectionKeys, frameState, effectiveRenderDistance()))) {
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

        if (hasPendingFrozenWork(pendingTerrainSectionKeys)) {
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
        if (!loadingCandidateObserved
                && (hasForegroundChunk(pendingBridgeChunkKeys, frameState, renderDistanceSections)
                || hasForegroundSection(pendingBridgeSectionKeys, frameState, renderDistanceSections))) {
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
        return evaluateFrozenEpoch(sharedFrameState.sectionKeys(), sceneReadiness);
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
        if (!committedFrontSectionKeys.isEmpty()) {
            return evaluateCommittedFront(renderableSectionKeys, sharedFrameState, sceneReadiness);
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
        if (sceneReadiness.pendingRtDynamicBuild()) {
            return RtScenePresentationGate.Decision.rejected(
                    RtSceneReadiness.RT_DYNAMIC_BUILD_PENDING_REASON,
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
                survivingCommittedSections
        );
        if (requiredSections == null) {
            return RtScenePresentationGate.Decision.rejected(MISSING_SHARED_SECTIONS_REASON, 0.0F);
        }
        float coverage = coverageOf(requiredSections, sharedFrameSectionKeys);
        if (!sharedFrameSectionKeys.containsAll(requiredSections)) {
            return RtScenePresentationGate.Decision.rejected(MISSING_SHARED_SECTIONS_REASON, coverage);
        }
        return RtScenePresentationGate.Decision.accepted(READY_REASON, 1.0F);
    }

    private Set<SectionKey> requiredSectionsForCandidateGeneration(
            RendererViewState candidateViewState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> survivingCommittedSections
    ) {
        if (!candidateViewState.authoritative()) {
            return survivingCommittedSections;
        }
        if (candidateViewState.revision() < committedFrontViewRevision) {
            return null;
        }
        if (candidateViewState.revision() == committedFrontViewRevision) {
            return survivingCommittedSections;
        }
        Set<SectionKey> candidateVisibleSections = new java.util.HashSet<>(candidateViewState.visibleSectionKeys());
        candidateVisibleSections.retainAll(renderableSectionKeys);
        return Set.copyOf(candidateVisibleSections);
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
        if (candidateViewState.authoritative() && candidateViewState.revision() > committedFrontViewRevision) {
            currentForeground = new java.util.HashSet<>(candidateViewState.visibleSectionKeys());
            currentForeground.retainAll(renderableSectionKeys);
            committedCoverage = new java.util.HashSet<>();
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
        }
        for (SectionKey key : currentForeground) {
            if (sharedFrameSectionKeys.contains(key)) {
                committedCoverage.add(key);
            }
        }
        if (committedCoverage.isEmpty()) {
            throw new IllegalStateException("presented world frame must retain foreground section coverage");
        }
        committedFrontSectionKeys = Set.copyOf(committedCoverage);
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
        if (visibleSectionKeys.isEmpty()) {
            return Set.of();
        }
        CameraSection camera = CameraSection.from(frameState);
        java.util.LinkedHashSet<SectionKey> selected = new java.util.LinkedHashSet<>();
        List<SectionKey> prioritizedVisibleSections = new java.util.ArrayList<>(visibleSectionKeys);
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
            Set<SectionKey> completedLoadingCandidate = new java.util.HashSet<>(loadingCandidate);
            completedLoadingCandidate.retainAll(renderableKeys);
            frozenEpoch = Set.copyOf(completedLoadingCandidate);
            return;
        }
        frozenEpoch = selectForegroundSections(frameState, renderableKeys, effectiveRenderDistance());
    }

    private boolean hasPendingFrozenWork(Set<SectionKey> pendingTerrainSectionKeys) {
        if (frozenEpoch.isEmpty()) {
            return false;
        }
        if (!java.util.Collections.disjoint(frozenEpoch, pendingTerrainSectionKeys)
                || !java.util.Collections.disjoint(frozenEpoch, pendingBridgeSectionKeys)) {
            return true;
        }
        for (ChunkKey chunkKey : pendingBridgeChunkKeys) {
            for (SectionKey sectionKey : frozenEpoch) {
                if (sectionKey.x() == chunkKey.x() && sectionKey.z() == chunkKey.z()) {
                    return true;
                }
            }
        }
        return false;
    }

    private int effectiveRenderDistance() {
        return renderDistanceSections > 0 ? renderDistanceSections : 1;
    }

    private void resetForCamera(CameraSection currentCameraSection) {
        cameraSection = Objects.requireNonNull(currentCameraSection, "currentCameraSection");
        visibleSectionsCamera = null;
        visibleSectionKeys = List.of();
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
        invalidatedSectionKeys = Set.of();
        loadingCandidateObserved = false;
        renderableSectionRevision = -1L;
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
        resetHandoff();
        renderDistanceSections = 0;
        pendingBridgeChunkKeys = Set.of();
        pendingBridgeSectionKeys = Set.of();
        committedFrontSectionKeys = Set.of();
        committedFrontViewRevision = -1L;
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
