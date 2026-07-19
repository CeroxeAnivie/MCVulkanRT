package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.SectionRevisionSnapshot;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtScenePresentationGate;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Owns the finite section epoch that may take over Minecraft's world surface.
 *
 * <p>Minecraft's loading lifecycle waits for the player's section, while world
 * streaming beyond the camera continues indefinitely. Waiting for the global
 * renderer revision therefore turns presentation readiness into a moving target.
 * The loading handoff instead accumulates persistent camera-local source slots
 * until Minecraft's authoritative frustum has stopped expanding, then freezes
 * one finite generation. RT must never present an early, smaller frustum merely
 * because it finished first: the frozen generation is required to contain the
 * current Minecraft view and must be wholly covered by the shared RT frame.</p>
 */
public final class RtForegroundSectionEpoch {
    public static final String READY_REASON = "foregroundSectionEpochReady";
    public static final String INVALID_FRAME_STATE_REASON = "foregroundSectionEpochMissingFrameState";
    public static final String EMPTY_EPOCH_REASON = "foregroundSectionEpochEmpty";
    static final String INITIAL_VIEW_SETTLING_REASON = "foregroundSectionEpochInitialViewSettling";
    public static final String MISSING_SHARED_SECTIONS_REASON = "foregroundSectionEpochMissingSharedSections";
    public static final String PENDING_FOREGROUND_SECTIONS_REASON = "foregroundSectionEpochPendingSections";
    private static final int MIN_PACKET_RESIDENT_PREWARM_SECTIONS = 2;
    private static final long INITIAL_VIEW_QUIESCENCE_NANOS = 50_000_000L;
    private static final int INITIAL_FRONT_MAX_SECTIONS = 32;
    private static final int SUCCESSOR_TRANSITION_BATCH_SECTIONS = 64;
    private static final int SUCCESSOR_GROWTH_BATCH_SECTIONS = 256;
    private static final int SOURCE_PREPARATION_LOOKAHEAD_SECTIONS = 256;
    private static final int SOURCE_PREPARATION_MAX_DENSE_RING_RADIUS = 64;
    private static final int MIN_INITIAL_SETTLED_SECTIONS = 256;
    private static final int MIN_INITIAL_SETTLEMENT_SECTION_DELTA = 64;

    private final int maxResidentSections;

    private CameraSection cameraSection;
    private CameraSection visibleSectionsCamera;
    private List<SectionKey> visibleSectionKeys = List.of();
    private Set<SectionKey> authoritativeVisibleSectionKeys = Set.of();
    /*
     * Packet-resident geometry is useful AS prewarm work, but it is not a
     * renderer-published visual generation. Keeping this ownership separate
     * prevents a small packet batch from ever becoming the main-world front.
     */
    private Set<SectionKey> prewarmGeneration = Set.of();
    /*
     * Persistent bootstrap ownership is intentionally broader than the
     * presentation epoch. Minecraft rotates visibleSections continuously, but
     * completed RT section slots must survive that rotation until first
     * takeover. This workset is monotonic only before the first commit; the
     * current frozenEpoch remains the strict visual-coverage contract.
     */
    private Set<SectionKey> bootstrapResidentWorkset = Set.of();
    private long bootstrapResidentGenerationRevision = -1L;
    private Set<SectionKey> loadingCandidate = Set.of();
    private Set<SectionKey> frozenEpoch = Set.of();
    private final Map<SectionKey, Long> completedBootstrapRenderableRevisions = new LinkedHashMap<>();
    private Set<SectionKey> invalidatedSectionKeys = Set.of();
    private PackedSectionMembership committedFrontSectionKeys = PackedSectionMembership.empty();
    /* One immutable topology workset is resolved while the committed front stays bound. */
    private PackedSectionMembership successorGenerationSectionKeys = PackedSectionMembership.empty();
    /* Frozen only after every workset member has produced renderable or empty topology. */
    private PackedSectionMembership successorPresentationSectionKeys = PackedSectionMembership.empty();
    /*
     * Authority members that completed CPU topology with zero triangles. They
     * are convergence progress, not presentation members, and must not be
     * selected again by every later bounded successor transaction.
     */
    private PackedSectionMembership resolvedEmptySuccessorSectionKeys = PackedSectionMembership.empty();
    private PackedSectionMembership retainedSourceSuccessorIdentity = PackedSectionMembership.empty();
    private PackedSectionMembership retainedSourceCommittedIdentity = PackedSectionMembership.empty();
    private PackedSectionMembership retainedSourceResolvedEmptyIdentity = PackedSectionMembership.empty();
    private PackedSectionMembership retainedSourcePublication = PackedSectionMembership.empty();
    private final PackedSectionMembership.Builder retainedSourceMembershipBuilder =
            PackedSectionMembership.builder(0);
    private boolean successorTopologyResolved;
    /*
     * A topology revision is scene-wide, while a successor owns one bounded
     * primitive generation. Keep the producer's section delta as the dirty
     * proof so unrelated mesh publications can advance the observed revision
     * without rebuilding this transaction's complete membership.
     */
    private boolean successorTopologyDirty;
    private boolean successorTopologyDeltaObserved;
    private long successorTopologySnapshotRevision = -1L;
    private long successorTopologyBuildCount;
    private long successorGenerationViewRevision = -1L;
    private long settledSuccessorAuthorityViewRevision = -1L;
    private Set<SectionKey> settledSuccessorCommittedFront = Set.of();
    private PackedSectionMembership sourcePreparationSectionKeys = PackedSectionMembership.empty();
    private final PackedSectionMembership.Builder sourcePreparationMembershipBuilder =
            PackedSectionMembership.builder(0);
    private final SourcePreparationFrontier sourcePreparationFrontier =
            new SourcePreparationFrontier();
    private PackedSectionMembership sourcePreparationAuthorityIdentity =
            PackedSectionMembership.empty();
    private boolean sourcePreparationCameraValid;
    private int sourcePreparationCameraSectionX;
    private int sourcePreparationCameraSectionY;
    private int sourcePreparationCameraSectionZ;
    private boolean sourcePreparationFirstWorldFrontPending;
    private Set<SectionKey> sourcePreparationCommittedFrontIdentity = Set.of();
    private Set<SectionKey> sourcePreparationSuccessorIdentity = Set.of();
    private Set<SectionKey> sourcePreparationResolvedEmptyIdentity = Set.of();
    private Set<SectionKey> sourcePreparationInvalidatedIdentity = Set.of();

    public RtForegroundSectionEpoch() {
        this(SceneDatabase.configuredResidentSectionCapacity());
    }

    /**
     * Owns the hard CPU/GPU working-set boundary independently from Minecraft's full authority.
     * Persistent section identities may outlive a view, but dense mesh/material/BLAS residency may not.
     */
    public RtForegroundSectionEpoch(int maxResidentSections) {
        if (maxResidentSections <= 0) {
            throw new IllegalArgumentException("maxResidentSections must be positive");
        }
        this.maxResidentSections = maxResidentSections;
    }
    /*
     * A committed front is a GPU generation, not merely a set of positions.
     * Keep the exact content revisions that reached the presented shared frame
     * so a later coverage rejection can prove whether a key disappeared or a
     * newer CPU/native generation was mixed into the comparison.
     */
    private Map<SectionKey, Long> committedFrontSectionContentRevisions = Map.of();
    private long committedFrontViewRevision = -1L;
    /*
     * Successful presentation is the authority boundary.  While all three
     * immutable source snapshots below retain identity, repeating coverage
     * containment checks cannot discover a new section or a removal; it only
     * rescans the same persistent scene data every frame.
     */
    private Set<SectionKey> lastPresentedRenderableSectionKeys = Set.of();
    private Set<SectionKey> lastPresentedSharedFrameSectionKeys = Set.of();
    private Map<SectionKey, Long> lastPresentedSharedFrameRevisions = Map.of();
    private long lastPresentedCandidateViewRevision = -1L;
    /*
     * Coverage is a property of immutable renderer publications, not of an
     * individual presentation attempt.  Keep the full proof beside the owner
     * of the foreground epoch so evaluate and post-present bookkeeping consume
     * the same result.  This mirrors RDG/GPUScene validation publication: a
     * changed identity or generation rebuilds the proof, while a stable frame
     * performs only identity/revision comparisons.
     */
    private CandidateValidationPublication candidateValidationPublication =
            CandidateValidationPublication.unavailable();
    private long invalidationGeneration;
    private long candidateValidationBuildCount;
    private boolean loadingCandidateObserved;
    /* Production opts in before Minecraft publishes its first frustum. */
    private boolean initialViewSettlementRequired;
    private boolean initialViewSettled;
    private long lastAuthoritativeVisibleChangeNanos;
    private long renderableSectionRevision = -1L;
    private int renderDistanceSections;
    private Set<ChunkKey> pendingBridgeChunkKeys = Set.of();
    private Set<SectionKey> pendingBridgeSectionKeys = Set.of();
    private long lastVisibleLogSignature = Long.MIN_VALUE;
    private long lastCandidateLogSignature = Long.MIN_VALUE;
    private long lastBootstrapGenerationDiagnosticSignature = Long.MIN_VALUE;
    private long lastCommittedRejectSignature = Long.MIN_VALUE;
    private long lastPendingFrozenDiagnosticSignature = Long.MIN_VALUE;
    /*
     * Minecraft continues replacing its frustum after the loading screen has
     * closed. Keep one compact, set-identity keyed record when that later
     * stream attempts to expand a sealed initial generation, so smoke can
     * distinguish intended successor work from a stalled first front without
     * burdening the frame hot path.
     */
    private long lastInitialFrontSuccessorDiagnosticSignature = Long.MIN_VALUE;
    private long authoritativeVisibleViewRevision = -1L;
    private long authoritativeVisibleFrameSequence;
    private CommittedFrontDiagnostic lastCommittedFrontDiagnostic = CommittedFrontDiagnostic.unavailable();
    /* Smoke-only: explains whether MC frustum churn invalidates the initial RT front. */
    private long smokeRebaseWindowStartNanos;
    private long smokeRebases;
    private long smokeRebasePreviousSections;
    private long smokeRebaseCurrentSections;
    private long smokeRebaseRetainedSections;
    private long smokeRebaseEnteredSections;
    private long smokeRebaseExitedSections;
    private CameraSection smokeLatestRebaseCamera;

    /**
     * Requires a quiet authoritative frustum before the first RT-owned frame.
     * Minecraft can publish a tiny player-local list while the occlusion graph
     * is still expanding toward the configured view distance.
     */
    public synchronized void requireInitialViewSettlement() {
        initialViewSettlementRequired = true;
        initialViewSettled = false;
        lastAuthoritativeVisibleChangeNanos = 0L;
    }

    public synchronized void observeVisibleSections(
            RendererFrameState frameState,
            List<SectionKey> observedVisibleSectionKeys,
            List<SectionKey> observedDrawableSectionKeys
    ) {
        observeVisibleSections(
                frameState,
                -1L,
                observedVisibleSectionKeys,
                observedDrawableSectionKeys
        );
    }

    /**
     * Captures the exact Minecraft view revision that published the visible
     * frustum.  The revision is diagnostic-only here: renderer behavior stays
     * driven by immutable key generations, while smoke can correlate a
     * suppressed initial rebase with the same authoritative view consumed by
     * the native BLAS/TLAS path.
     */
    public synchronized void observeVisibleSections(
            RendererFrameState frameState,
            long viewRevision,
            List<SectionKey> observedVisibleSectionKeys,
            List<SectionKey> observedDrawableSectionKeys
    ) {
        observeVisibleSections(
                frameState,
                viewRevision,
                observedVisibleSectionKeys,
                Set.copyOf(observedVisibleSectionKeys),
                observedDrawableSectionKeys
        );
    }

    /**
     * Consumes one renderer view publication with its already-immutable membership index.
     *
     * <p>The list preserves deterministic generation order; the set provides
     * containment without rebuilding a large {@code SetN} at every ownership
     * boundary. Callers retaining a mutable set must use the overload above,
     * which takes a defensive copy.</p>
     */
    public synchronized void observeVisibleSections(
            RendererFrameState frameState,
            long viewRevision,
            List<SectionKey> observedVisibleSectionKeys,
            Set<SectionKey> immutableVisibleSectionMembership,
            List<SectionKey> observedDrawableSectionKeys
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(observedVisibleSectionKeys, "observedVisibleSectionKeys");
        Objects.requireNonNull(immutableVisibleSectionMembership, "immutableVisibleSectionMembership");
        Objects.requireNonNull(observedDrawableSectionKeys, "observedDrawableSectionKeys");
        if (viewRevision < -1L) {
            throw new IllegalArgumentException("viewRevision must be at least -1");
        }
        Set<SectionKey> observedVisibleSet = immutableVisibleSectionMembership;
        if (!observedVisibleSet.containsAll(observedDrawableSectionKeys)) {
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
        if (viewRevision >= 0L && authoritativeVisibleViewRevision > viewRevision) {
            throw new IllegalArgumentException("viewRevision must not move backwards");
        }
        if (viewRevision >= 0L
                && authoritativeVisibleViewRevision == viewRevision
                && !authoritativeVisibleSectionKeys.equals(observedVisibleSet)) {
            throw new IllegalStateException("one view revision published conflicting section membership");
        }
        boolean membershipChanged = viewRevision >= 0L
                ? authoritativeVisibleViewRevision != viewRevision
                : !authoritativeVisibleSectionKeys.equals(observedVisibleSet);
        boolean initialSettlementChanged = membershipChanged
                && initialViewSettlementRequired
                && !initialViewSettled
                && initialSettlementNeedsReset(
                        authoritativeVisibleSectionKeys.size(),
                        observedVisibleSet.size()
                );
        boolean viewRelevanceChanged = currentCameraSection.equals(visibleSectionsCamera)
                && membershipChanged;
        if (viewRelevanceChanged && !loadingCandidateObserved && initialSettlementChanged) {
            resetHandoff();
        }
        visibleSectionsCamera = currentCameraSection;
        visibleSectionKeys = List.copyOf(observedVisibleSectionKeys);
        authoritativeVisibleSectionKeys = observedVisibleSet;
        authoritativeVisibleViewRevision = viewRevision;
        authoritativeVisibleFrameSequence = frameState.sequence();
        if (initialSettlementChanged) {
            lastAuthoritativeVisibleChangeNanos = System.nanoTime();
            initialViewSettled = false;
        }
        accumulateBootstrapResidentWorkset(observedVisibleSet, viewRevision);
        reconcileAuthoritativeVisibleGeneration();
        long visibleSignature = keySetSignature(observedVisibleSectionKeys);
        if (RtTakeoverTimeline.verboseIoEnabled() && visibleSignature != lastVisibleLogSignature) {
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

    public synchronized void observeVisibleSections(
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
    public synchronized boolean observeCompletedBootstrapGeneration(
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
    public synchronized boolean observeCompletedBootstrapGeneration(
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
        prewarmGeneration = candidate;
        MCVulkanRT.LOGGER.info(
                "rt foreground input: T={}ms, edge=prewarmGeneration, source=packetResident, sections={}, fingerprint=0x{}, visualGenerationSealed={}",
                RtTakeoverTimeline.elapsedMillis(),
                prewarmGeneration.size(),
                Long.toUnsignedString(keyFingerprint(prewarmGeneration), 16),
                !frozenEpoch.isEmpty()
        );
        return true;
    }

    /**
     * Returns the current Minecraft authority as the continuous build target.
     *
     * <p>The presented front and the build target deliberately have different
     * lifetimes. The former remains immutable until a complete successor shared
     * frame exists; the latter must follow every {@code LevelExtractor}
     * publication so newly visible sections are admitted to extraction, CPU
     * meshing, BLAS and the successor TLAS. Treating the first committed front
     * as the perpetual build priority creates a circular dependency: a successor
     * can only replace the front after it reaches TLAS, but it can never reach
     * TLAS when the queue continues to prioritize the old front.</p>
     */
    public synchronized Set<SectionKey> bootstrapPrioritySectionKeys(boolean firstWorldFrontPending) {
        if (firstWorldFrontPending) {
            if (!frozenEpoch.isEmpty()) {
                return frozenEpoch;
            }
            if (!bootstrapResidentWorkset.isEmpty()) {
                return bootstrapResidentWorkset;
            }
            if (!authoritativeVisibleSectionKeys.isEmpty()) {
                return authoritativeVisibleSectionKeys;
            }
            return prewarmGeneration;
        }
        if (!successorGenerationSectionKeys.isEmpty()) {
            return successorTopologyResolved
                    ? successorPresentationSectionKeys
                    : successorGenerationSectionKeys;
        }
        if (!authoritativeVisibleSectionKeys.isEmpty()) {
            return authoritativeVisibleSectionKeys;
        }
        return frozenEpoch;
    }

    /**
     * Returns a bounded source-production ticket ahead of the atomic native successor.
     *
     * <p>The native BLAS/TLAS view remains the current 64-section transaction,
     * but Minecraft extraction and CPU meshing may prepare a finite lookahead
     * while that transaction crosses the presentation boundary. This removes
     * the artificial source -> mesh -> BLAS -> present -> next-source serial
     * chain without allowing a growing 32-chunk authority to replace the
     * immutable successor.</p>
     */
    public synchronized Set<SectionKey> sourcePreparationSectionKeys(
            RendererViewState authoritativeView,
            boolean firstWorldFrontPending
    ) {
        Objects.requireNonNull(authoritativeView, "authoritativeView");
        if (firstWorldFrontPending || committedFrontSectionKeys.isEmpty() || !authoritativeView.authoritative()) {
            return bootstrapPrioritySectionKeys(firstWorldFrontPending);
        }
        PackedSectionMembership authority = authoritativeView.visibleSectionMembership();
        if (sourcePreparationAuthorityIdentity == authority
                && sourcePreparationCameraValid == authoritativeView.cameraValid()
                && (!authoritativeView.cameraValid()
                        || (sourcePreparationCameraSectionX == authoritativeView.cameraSectionX()
                                && sourcePreparationCameraSectionY == authoritativeView.cameraSectionY()
                                && sourcePreparationCameraSectionZ == authoritativeView.cameraSectionZ()))
                && sourcePreparationFirstWorldFrontPending == firstWorldFrontPending
                && sourcePreparationCommittedFrontIdentity == committedFrontSectionKeys
                && sourcePreparationSuccessorIdentity == successorGenerationSectionKeys
                && sourcePreparationResolvedEmptyIdentity == resolvedEmptySuccessorSectionKeys
                && sourcePreparationInvalidatedIdentity == invalidatedSectionKeys) {
            return sourcePreparationSectionKeys;
        }

        Set<SectionKey> currentTransaction = successorGenerationSectionKeys.isEmpty()
                ? committedFrontSectionKeys
                : successorGenerationSectionKeys;
        Comparator<SectionKey> priority = successorPriority(authoritativeView);
        List<SectionKey> lookahead = sourcePreparationFrontier.select(
                authority,
                authoritativeView,
                priority,
                currentTransaction,
                committedFrontSectionKeys,
                resolvedEmptySuccessorSectionKeys,
                invalidatedSectionKeys
        );

        sourcePreparationMembershipBuilder.reset(currentTransaction.size() + lookahead.size());
        for (SectionKey key : currentTransaction) {
            sourcePreparationMembershipBuilder.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
        }
        for (SectionKey key : lookahead) {
            sourcePreparationMembershipBuilder.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
        }
        sourcePreparationSectionKeys = sourcePreparationMembershipBuilder.buildCanonical(
                sourcePreparationSectionKeys
        );
        sourcePreparationAuthorityIdentity = authority;
        sourcePreparationCameraValid = authoritativeView.cameraValid();
        sourcePreparationCameraSectionX = authoritativeView.cameraSectionX();
        sourcePreparationCameraSectionY = authoritativeView.cameraSectionY();
        sourcePreparationCameraSectionZ = authoritativeView.cameraSectionZ();
        sourcePreparationFirstWorldFrontPending = firstWorldFrontPending;
        sourcePreparationCommittedFrontIdentity = committedFrontSectionKeys;
        sourcePreparationSuccessorIdentity = successorGenerationSectionKeys;
        sourcePreparationResolvedEmptyIdentity = resolvedEmptySuccessorSectionKeys;
        sourcePreparationInvalidatedIdentity = invalidatedSectionKeys;
        return sourcePreparationSectionKeys;
    }

    /**
     * Minecraft repopulates visibleSections for every frustum extraction.  Do
     * not mutate an in-flight RT transaction from that moving list; capture the
     * first post-present authoritative snapshot and advance only after it has
     * complete shared-frame coverage.
     */
    public synchronized boolean captureSuccessorGeneration(RendererViewState authoritativeView) {
        return captureSuccessorGeneration(
                authoritativeView,
                productionSuccessorAdditionLimit(committedFrontSectionKeys.size(), maxResidentSections)
        );
    }

    /**
     * Separates bootstrap growth throughput from full-window transition latency.
     *
     * <p>While free physical slots remain, a larger batch fills those slots without evicting a
     * presented primitive. Publishing every 64 additions forced the same material/TLAS/coverage
     * transaction roughly sixty times on the path to a 4096-section front. Once the window is full,
     * the smaller batch remains mandatory: it bounds the amount of stable terrain replaced by one
     * atomic camera-local slide.</p>
     */
    public static int productionSuccessorAdditionLimit(int committedSections, int maxResidentSections) {
        if (committedSections < 0 || maxResidentSections <= 0 || committedSections > maxResidentSections) {
            throw new IllegalArgumentException("invalid successor residency accounting");
        }
        return committedSections < maxResidentSections
                ? SUCCESSOR_GROWTH_BATCH_SECTIONS
                : SUCCESSOR_TRANSITION_BATCH_SECTIONS;
    }

    /** True while one immutable CPU mesh -> BLAS -> TLAS successor is in flight. */
    public synchronized boolean hasInFlightSuccessorGeneration() {
        return !successorGenerationSectionKeys.isEmpty();
    }

    /**
     * Reports that this exact authority/front pair was already proven converged.
     * Identity on the committed front avoids an O(n) equality scan on every
     * successful present while still invalidating immediately after a commit.
     */
    public synchronized boolean successorAuthoritySettled(RendererViewState authoritativeView) {
        Objects.requireNonNull(authoritativeView, "authoritativeView");
        return successorGenerationSectionKeys.isEmpty()
                && settledSuccessorAuthorityViewRevision == authoritativeView.revision()
                && settledSuccessorCommittedFront == committedFrontSectionKeys;
    }

    private boolean captureSuccessorGeneration(RendererViewState authoritativeView, int maxAdditions) {
        Objects.requireNonNull(authoritativeView, "authoritativeView");
        if (maxAdditions <= 0) {
            throw new IllegalArgumentException("successor addition batch must be positive");
        }
        if (!authoritativeView.authoritative()
                || committedFrontSectionKeys.isEmpty()
                || authoritativeView.visibleSectionKeys().isEmpty()) {
            return false;
        }

        Set<SectionKey> desiredSections = authoritativeVisibleViewRevision == authoritativeView.revision()
                ? authoritativeVisibleSectionKeys
                : authoritativeView.visibleSectionMembership();
        if (!successorGenerationSectionKeys.isEmpty()) {
            /*
             * View omission is not a lifetime event. Minecraft rotates the authoritative frustum
             * while the camera moves, so treating a missing key as retirement repeatedly discarded
             * the same CPU mesh -> BLAS -> TLAS transaction before it could reach presentation.
             * Explicit section removal/chunk unload owns retirement and updates this immutable
             * successor through observeExplicitWorldRemovals; every ordinary newer view waits for
             * the current generation to commit, then becomes the next camera-local transaction.
             */
            return false;
        }
        if (!resolvedEmptySuccessorSectionKeys.isEmpty()
                && !desiredSections.containsAll(resolvedEmptySuccessorSectionKeys)) {
            LinkedHashSet<SectionKey> retainedEmpty = new LinkedHashSet<>(
                    resolvedEmptySuccessorSectionKeys
            );
            retainedEmpty.retainAll(desiredSections);
            resolvedEmptySuccessorSectionKeys = PackedSectionMembership.copyOf(retainedEmpty);
        }
        LinkedHashSet<SectionKey> retainedCandidates = new LinkedHashSet<>();
        for (SectionKey committed : committedFrontSectionKeys) {
            if (desiredSections.contains(committed) && !invalidatedSectionKeys.contains(committed)) {
                retainedCandidates.add(committed);
            }
        }

        Comparator<SectionKey> priority = successorPriority(authoritativeView);
        PriorityQueue<SectionKey> nearestAdditions = new PriorityQueue<>(maxAdditions, priority.reversed());
        for (SectionKey desired : desiredSections) {
            if (retainedCandidates.contains(desired)
                    || invalidatedSectionKeys.contains(desired)
                    || resolvedEmptySuccessorSectionKeys.contains(desired)) {
                continue;
            }
            if (nearestAdditions.size() < maxAdditions) {
                nearestAdditions.add(desired);
            } else if (priority.compare(desired, nearestAdditions.peek()) < 0) {
                nearestAdditions.poll();
                nearestAdditions.add(desired);
            }
        }
        /*
         * A successor is a bounded replacement transaction, not a growing union. Keep the nearest
         * committed members and at most one finite addition batch, then select the best fixed-size
         * camera-local window from that union. At capacity every admitted near section therefore
         * retires one farther section instead of increasing dense residency toward the full 32K
         * Minecraft authority.
         */
        PriorityQueue<SectionKey> selectedWindow = new PriorityQueue<>(
                maxResidentSections, priority.reversed()
        );
        for (SectionKey candidate : retainedCandidates) {
            offerBoundedPriority(selectedWindow, candidate, maxResidentSections, priority);
        }
        for (SectionKey candidate : nearestAdditions) {
            offerBoundedPriority(selectedWindow, candidate, maxResidentSections, priority);
        }
        LinkedHashSet<SectionKey> nextGeneration = new LinkedHashSet<>(selectedWindow);
        int admittedAdditions = 0;
        for (SectionKey candidate : nextGeneration) {
            if (!committedFrontSectionKeys.contains(candidate)) {
                admittedAdditions++;
            }
        }

        PackedSectionMembership nextGenerationMembership = PackedSectionMembership.canonicalDistinct(
                nextGeneration,
                committedFrontSectionKeys
        );
        if (nextGenerationMembership.isEmpty() || nextGenerationMembership == committedFrontSectionKeys) {
            settledSuccessorAuthorityViewRevision = authoritativeView.revision();
            settledSuccessorCommittedFront = committedFrontSectionKeys;
            return false;
        }

        clearSettledSuccessorAuthority();
        int previousSections = successorGenerationSectionKeys.size();
        successorGenerationSectionKeys = nextGenerationMembership;
        successorPresentationSectionKeys = PackedSectionMembership.empty();
        successorTopologyResolved = false;
        successorTopologyDirty = true;
        successorTopologySnapshotRevision = -1L;
        successorGenerationViewRevision = authoritativeView.revision();
        clearSourcePreparationCache();
        if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            MCVulkanRT.LOGGER.info(
                    "rt successor generation captured: T={}ms, committedViewRevision={}, successorViewRevision={}, committedSections={}, previousSuccessorSections={}, successorSections={}, additions={}, resolvedEmptySections={}, desiredSections={}, fingerprint=0x{}",
                    RtTakeoverTimeline.elapsedMillis(),
                    committedFrontViewRevision,
                    successorGenerationViewRevision,
                    committedFrontSectionKeys.size(),
                    previousSections,
                    successorGenerationSectionKeys.size(),
                    admittedAdditions,
                    resolvedEmptySuccessorSectionKeys.size(),
                    desiredSections.size(),
                    Long.toUnsignedString(keyFingerprint(successorGenerationSectionKeys), 16)
            );
        }
        return true;
    }

    private static void offerBoundedPriority(
            PriorityQueue<SectionKey> selected,
            SectionKey candidate,
            int capacity,
            Comparator<SectionKey> priority
    ) {
        if (selected.size() < capacity) {
            selected.add(candidate);
        } else if (priority.compare(candidate, selected.peek()) < 0) {
            selected.poll();
            selected.add(candidate);
        }
    }

    private static Comparator<SectionKey> successorPriority(RendererViewState view) {
        Comparator<SectionKey> stable = Comparator.comparingInt(SectionKey::x)
                .thenComparingInt(SectionKey::y)
                .thenComparingInt(SectionKey::z);
        if (!view.cameraValid()) {
            return stable;
        }
        return Comparator
                .comparingLong((SectionKey key) -> Math.max(
                        absoluteDifference(key.x(), view.cameraSectionX()),
                        absoluteDifference(key.z(), view.cameraSectionZ())
                ))
                .thenComparingLong(key -> absoluteDifference(key.y(), view.cameraSectionY()))
                .thenComparing(stable);
    }

    private static long absoluteDifference(int first, int second) {
        return Math.abs((long) first - second);
    }

    /**
     * Reuses bounded scratch storage while selecting only camera-near authority columns.
     *
     * <p>Horizontal Chebyshev distance is the primary successor key, so a complete
     * ring can be finalized without inspecting any later ring. Normal Minecraft
     * views therefore touch only the columns needed to fill the 256-slot lookahead.
     * The bounded fallback exists for synthetic sparse or camera-disjoint authority:
     * it preserves exact ordering without allowing an unbounded empty-ring walk.</p>
     */
    private static final class SourcePreparationFrontier {
        private final ArrayList<SectionKey> ringCandidates = new ArrayList<>();
        private final ArrayList<SectionKey> selected = new ArrayList<>(
                SOURCE_PREPARATION_LOOKAHEAD_SECTIONS
        );

        private List<SectionKey> select(
                PackedSectionMembership authority,
                RendererViewState view,
                Comparator<SectionKey> priority,
                Set<SectionKey> currentTransaction,
                Set<SectionKey> committedFront,
                Set<SectionKey> resolvedEmpty,
                Set<SectionKey> invalidated
        ) {
            selected.clear();
            if (authority.isEmpty()) {
                return selected;
            }
            if (!view.cameraValid()) {
                selectBoundedFromCanonicalAuthority(
                        authority,
                        priority,
                        currentTransaction,
                        committedFront,
                        resolvedEmpty,
                        invalidated
                );
                return selected;
            }

            int scannedAuthoritySections = 0;
            for (long radius = 0L;
                    radius <= SOURCE_PREPARATION_MAX_DENSE_RING_RADIUS;
                    radius++) {
                ringCandidates.clear();
                scannedAuthoritySections += collectRing(
                        authority,
                        view.cameraSectionX(),
                        view.cameraSectionZ(),
                        radius,
                        currentTransaction,
                        committedFront,
                        resolvedEmpty,
                        invalidated
                );
                ringCandidates.sort(priority);
                int remaining = SOURCE_PREPARATION_LOOKAHEAD_SECTIONS - selected.size();
                int accepted = Math.min(remaining, ringCandidates.size());
                selected.addAll(ringCandidates.subList(0, accepted));
                if (selected.size() == SOURCE_PREPARATION_LOOKAHEAD_SECTIONS
                        || scannedAuthoritySections >= authority.size()) {
                    return selected;
                }
            }

            selectBoundedFromCanonicalAuthority(
                    authority,
                    priority,
                    currentTransaction,
                    committedFront,
                    resolvedEmpty,
                    invalidated
            );
            return selected;
        }

        private int collectRing(
                PackedSectionMembership authority,
                int cameraX,
                int cameraZ,
                long radius,
                Set<SectionKey> currentTransaction,
                Set<SectionKey> committedFront,
                Set<SectionKey> resolvedEmpty,
                Set<SectionKey> invalidated
        ) {
            if (radius == 0L) {
                return collectColumn(
                        authority,
                        cameraX,
                        cameraZ,
                        currentTransaction,
                        committedFront,
                        resolvedEmpty,
                        invalidated
                );
            }

            int scanned = 0;
            long minX = (long) cameraX - radius;
            long maxX = (long) cameraX + radius;
            long minZ = (long) cameraZ - radius;
            long maxZ = (long) cameraZ + radius;
            for (long x = minX; x <= maxX; x++) {
                scanned += collectColumn(
                        authority, x, minZ,
                        currentTransaction, committedFront, resolvedEmpty, invalidated
                );
                scanned += collectColumn(
                        authority, x, maxZ,
                        currentTransaction, committedFront, resolvedEmpty, invalidated
                );
            }
            for (long z = minZ + 1L; z < maxZ; z++) {
                scanned += collectColumn(
                        authority, minX, z,
                        currentTransaction, committedFront, resolvedEmpty, invalidated
                );
                scanned += collectColumn(
                        authority, maxX, z,
                        currentTransaction, committedFront, resolvedEmpty, invalidated
                );
            }
            return scanned;
        }

        private int collectColumn(
                PackedSectionMembership authority,
                long columnX,
                long columnZ,
                Set<SectionKey> currentTransaction,
                Set<SectionKey> committedFront,
                Set<SectionKey> resolvedEmpty,
                Set<SectionKey> invalidated
        ) {
            if (columnX < Integer.MIN_VALUE || columnX > Integer.MAX_VALUE
                    || columnZ < Integer.MIN_VALUE || columnZ > Integer.MAX_VALUE) {
                return 0;
            }
            Set<SectionKey> column = authority.sectionsInChunk((int) columnX, (int) columnZ);
            for (SectionKey candidate : column) {
                if (eligible(
                        candidate,
                        currentTransaction,
                        committedFront,
                        resolvedEmpty,
                        invalidated
                )) {
                    ringCandidates.add(candidate);
                }
            }
            return column.size();
        }

        private void selectBoundedFromCanonicalAuthority(
                PackedSectionMembership authority,
                Comparator<SectionKey> priority,
                Set<SectionKey> currentTransaction,
                Set<SectionKey> committedFront,
                Set<SectionKey> resolvedEmpty,
                Set<SectionKey> invalidated
        ) {
            selected.clear();
            for (SectionKey candidate : authority) {
                if (!eligible(
                        candidate,
                        currentTransaction,
                        committedFront,
                        resolvedEmpty,
                        invalidated
                )) {
                    continue;
                }
                int insertion = Collections.binarySearch(selected, candidate, priority);
                if (insertion < 0) {
                    insertion = -insertion - 1;
                }
                if (insertion >= SOURCE_PREPARATION_LOOKAHEAD_SECTIONS) {
                    continue;
                }
                selected.add(insertion, candidate);
                if (selected.size() > SOURCE_PREPARATION_LOOKAHEAD_SECTIONS) {
                    selected.remove(SOURCE_PREPARATION_LOOKAHEAD_SECTIONS);
                }
            }
        }

        private static boolean eligible(
                SectionKey candidate,
                Set<SectionKey> currentTransaction,
                Set<SectionKey> committedFront,
                Set<SectionKey> resolvedEmpty,
                Set<SectionKey> invalidated
        ) {
            return !currentTransaction.contains(candidate)
                    && !committedFront.contains(candidate)
                    && !resolvedEmpty.contains(candidate)
                    && !invalidated.contains(candidate);
        }
    }

    /** Test-only entry point for proving batch boundaries without allocating a production-sized generation. */
    public synchronized boolean captureSuccessorGenerationForTest(
            RendererViewState authoritativeView,
            int maxAdditions
    ) {
        return captureSuccessorGeneration(authoritativeView, maxAdditions);
    }

    /**
     * Converts a completed topology workset into the exact native/TLAS
     * successor. Empty meshes are resolved work but never presentation members.
     */
    public synchronized boolean refreshSuccessorTopology(
            SectionMeshCache.RenderableSectionsSnapshot topology
    ) {
        Objects.requireNonNull(topology, "topology");
        if (successorGenerationSectionKeys.isEmpty()
                || topology.revision() == successorTopologySnapshotRevision) {
            return false;
        }
        successorTopologySnapshotRevision = topology.revision();
        boolean rebuildMembership = !successorTopologyDeltaObserved || successorTopologyDirty;
        successorTopologyDeltaObserved = false;
        successorTopologyDirty = false;
        if (!rebuildMembership) {
            return false;
        }
        successorTopologyBuildCount++;
        if (!topology.resolvedSectionKeys().containsAll(successorGenerationSectionKeys)) {
            boolean changed = successorTopologyResolved;
            successorPresentationSectionKeys = PackedSectionMembership.empty();
            successorTopologyResolved = false;
            return changed;
        }

        PackedSectionMembership nextPresentationSections =
                successorGenerationSectionKeys.intersect(topology.sectionKeys());
        if (nextPresentationSections.size() == successorPresentationSectionKeys.size()
                && nextPresentationSections.containsAll(successorPresentationSectionKeys)) {
            nextPresentationSections = successorPresentationSectionKeys;
        }
        boolean changed = !successorTopologyResolved
                || successorPresentationSectionKeys != nextPresentationSections;
        successorPresentationSectionKeys = nextPresentationSections;
        successorTopologyResolved = true;
        return changed;
    }

    public synchronized boolean refreshSuccessorTopologyForTest(
            SectionMeshCache.RenderableSectionsSnapshot topology
    ) {
        return refreshSuccessorTopology(topology);
    }

    /**
     * Invalidates empty-topology progress only for sections that produced a new
     * CPU mesh result. A later non-empty rebuild must be eligible for the next
     * successor, while unrelated scene updates keep the completed empty work
     * out of the bounded queue.
     */
    public synchronized void observeSuccessorTopologyChanges(Set<SectionKey> changedSectionKeys) {
        Objects.requireNonNull(changedSectionKeys, "changedSectionKeys");
        if (changedSectionKeys.isEmpty()) {
            return;
        }
        successorTopologyDeltaObserved = true;
        for (SectionKey changed : changedSectionKeys) {
            if (successorGenerationSectionKeys.contains(changed)) {
                successorTopologyDirty = true;
                break;
            }
        }
        if (resolvedEmptySuccessorSectionKeys.isEmpty()) {
            return;
        }
        LinkedHashSet<SectionKey> retained = null;
        for (SectionKey changed : changedSectionKeys) {
            if (!resolvedEmptySuccessorSectionKeys.contains(changed)) {
                continue;
            }
            if (retained == null) {
                retained = new LinkedHashSet<>(resolvedEmptySuccessorSectionKeys);
            }
            retained.remove(changed);
        }
        if (retained != null) {
            resolvedEmptySuccessorSectionKeys = PackedSectionMembership.copyOf(retained);
            clearSettledSuccessorAuthority();
        }
    }

    public synchronized Set<SectionKey> resolvedEmptySuccessorSectionKeysForTest() {
        return resolvedEmptySuccessorSectionKeys;
    }

    public synchronized int resolvedEmptySuccessorSectionCount() {
        return resolvedEmptySuccessorSectionKeys.size();
    }

    public synchronized long successorTopologyBuildCountForTest() {
        return successorTopologyBuildCount;
    }

    public synchronized RendererViewState nativeBuildGenerationView(
            RendererViewState minecraftView,
            RendererFrameState frameState,
            boolean firstWorldFrontPending
    ) {
        Objects.requireNonNull(minecraftView, "minecraftView");
        Objects.requireNonNull(frameState, "frameState");
        if (firstWorldFrontPending && !frozenEpoch.isEmpty()) {
            /*
             * Do not pass the rotating Minecraft frustum or the expanding
             * resident union into native admission.  The sealed epoch is the
             * exact first-frame coverage contract and must also be the native
             * BLAS scheduler's authoritative foreground set; otherwise an
             * all-resident view makes RtSectionBlasCache build in arrival
             * order, leaving the first front permanently behind streaming.
             *
             * Persistent resident slots remain in the cache independently.
             * This view exists only to give the native scheduler the same
             * finite priority set that presentation will later prove.
             */
            return RendererViewState.minecraft(
                    authoritativeVisibleViewRevision >= 0L
                            ? authoritativeVisibleViewRevision
                            : minecraftView.revision(),
                    frameState,
                    PackedSectionMembership.canonicalDistinct(frozenEpoch)
            );
        }
        Set<SectionKey> buildKeys = bootstrapPrioritySectionKeys(firstWorldFrontPending);
        long revision = !firstWorldFrontPending && successorGenerationViewRevision >= 0L
                ? successorGenerationViewRevision
                : minecraftView.revision();
        if (!firstWorldFrontPending && successorTopologyResolved) {
            return RendererViewState.minecraft(
                    revision,
                    frameState,
                    PackedSectionMembership.canonicalDistinct(buildKeys)
            );
        }
        return buildKeys.isEmpty()
                ? minecraftView
                : RendererViewState.minecraft(
                        revision,
                        frameState,
                        PackedSectionMembership.canonicalDistinct(buildKeys)
                );
    }

    synchronized int activeBuildGenerationSectionCount(boolean firstWorldFrontPending) {
        return bootstrapPrioritySectionKeys(firstWorldFrontPending).size();
    }

    public synchronized long activeBuildGenerationViewRevision(boolean firstWorldFrontPending) {
        if (firstWorldFrontPending && !bootstrapResidentWorkset.isEmpty()) {
            return bootstrapResidentGenerationRevision;
        }
        return !firstWorldFrontPending && successorGenerationViewRevision >= 0L
                ? successorGenerationViewRevision
                : -1L;
    }

    public synchronized boolean refreshLoadingForegroundTransaction(
            RendererFrameState frameState,
            SectionMeshCache sectionMeshCache
    ) {
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        /*
         * Kept as a package-visible compatibility seam for older callers and
         * focused tests. It must never seal a first front: Minecraft publishes
         * visibleSections while its asynchronous occlusion graph is still
         * replacing the initial frustum. Sealing here bypassed the quiescence
         * and pending-ingestion checks in observeLoadingFrame, which allowed a
         * sparse 21-section RT frame before the same view grew to thousands of
         * sections. The loading-frame state machine is the sole owner of the
         * first-front transition.
         */
        return false;
    }

    public synchronized void observeBridgeTerrainBacklog(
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

    public synchronized void observeLoadingFrame(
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
        if (initialViewSettlementRequired && !initialViewSettled) {
            /*
             * Frustum stability and mesh completion are separate contracts.
             * Requiring every pending 32-chunk ingestion here postponed first
             * sealing until the entire world radius had already converged;
             * hasPendingFrozenWork below remains the strict no-partial-frame
             * gate for the immutable generation we actually seal.
             */
            if (!initialViewReadyForSealing(
                    loadingScreenActive,
                    candidate.isEmpty(),
                    initialViewQuiescent()
            )) {
                return;
            }
            initialViewSettled = true;
            MCVulkanRT.LOGGER.info(
                    "rt foreground input: T={}ms, edge=initialViewSettled, viewRevision={}, sections={}, residentSections={}, quiescenceMillis={}",
                    RtTakeoverTimeline.elapsedMillis(),
                    authoritativeVisibleViewRevision,
                    candidate.size(),
                    bootstrapResidentWorkset.size(),
                    INITIAL_VIEW_QUIESCENCE_NANOS / 1_000_000L
            );
        }
        if (!candidate.isEmpty() && frozenEpoch.isEmpty()) {
            /*
             * A shared RT frame contains geometry-bearing sections only. An
             * air section is valid source progress, but it has no BLAS/TLAS
             * instance and can therefore never appear in sharedFrameKeys.
             * Freezing it into the first visual contract made the gate wait
             * forever for a deliberately absent instance. Restrict the
             * bounded first front to topology already known renderable; later
             * visible growth, including empty sections, remains successor
             * ownership rather than presentation coverage.
             */
            Set<SectionKey> initialFront = selectInitialFrontSections(
                    frameState,
                    intersection(candidate, renderableSections.sectionKeys())
            );
            if (initialFront.isEmpty()) {
                return;
            }
            loadingCandidate = initialFront;
            loadingCandidateObserved = true;
            frozenEpoch = initialFront;
            MCVulkanRT.LOGGER.info(
                    "rt foreground input: T={}ms, edge=firstVisualGenerationSealed, source=cameraLocalLoadingFront, viewRevision={}, sections={}, authoritativeSections={}, fingerprint=0x{}, prewarmSections={}, prewarmFingerprint=0x{}",
                    RtTakeoverTimeline.elapsedMillis(),
                    authoritativeVisibleViewRevision,
                    frozenEpoch.size(),
                    candidate.size(),
                    Long.toUnsignedString(keyFingerprint(frozenEpoch), 16),
                    prewarmGeneration.size(),
                    Long.toUnsignedString(keyFingerprint(prewarmGeneration), 16)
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

    public synchronized RtScenePresentationGate.Decision evaluate(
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

    public synchronized RtScenePresentationGate.Decision evaluate(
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

    public synchronized RtScenePresentationGate.Decision evaluate(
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
        long currentRenderableRevision = sectionMeshCache.knownTopologyRevision();
        if (currentRenderableRevision != renderableSectionRevision || frozenEpoch.isEmpty()) {
            renderableSections = sectionMeshCache.snapshotKnownRenderableSections();
            renderableSectionRevision = renderableSections.revision();
        }
        /*
         * knownRenderableSections is an asynchronous RT mesh-cache snapshot,
         * not Minecraft's section-lifetime authority. During initial streaming
         * it can temporarily omit a still-resident frozen key while CPU/BLAS
         * work is in flight. Treating that omission as a world removal cleared
         * the visual epoch and then fell back to an oversized renderable set.
         * Explicit remove/unload updates remain the only removal authority.
        */
        if (frozenEpoch.isEmpty()) {
            if (initialViewSettlementRequired && !initialViewSettled) {
                return RtScenePresentationGate.Decision.rejected(INITIAL_VIEW_SETTLING_REASON, 0.0F);
            }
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

    public synchronized RtScenePresentationGate.Decision evaluateForTest(
            RendererFrameState frameState,
            Set<SectionKey> renderableSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys,
            RtSceneReadiness sceneReadiness
    ) {
        return evaluateSectionSets(frameState, renderableSectionKeys, sharedFrameSectionKeys, sceneReadiness);
    }

    public synchronized RtScenePresentationGate.Decision evaluateForTest(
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

    public synchronized RtScenePresentationGate.Decision evaluateCompletedFrame(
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
        refreshSuccessorTopology(renderableSections);
        if (!committedFrontSectionKeys.isEmpty()) {
            return evaluateCommittedFront(
                    renderableSections.sectionKeys(),
                    sharedFrameState,
                    sceneReadiness
            );
        }
        if (frozenEpoch.isEmpty()) {
            if (initialViewSettlementRequired && !initialViewSettled) {
                return RtScenePresentationGate.Decision.rejected(INITIAL_VIEW_SETTLING_REASON, 0.0F);
            }
            freezeCurrentForegroundIfReady(frameState, sectionMeshCache);
        }
        if (authoritativeVisibleSectionKeys.isEmpty()) {
            return RtScenePresentationGate.Decision.rejected(EMPTY_EPOCH_REASON, 0.0F);
        }
        return evaluateFrozenEpoch(sharedFrameState.sectionKeys(), sceneReadiness);
    }

    public synchronized RtScenePresentationGate.Decision evaluatePresentationFrame(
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

    public synchronized RtScenePresentationGate.Decision evaluatePresentationFrame(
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

    public synchronized RtScenePresentationGate.Decision evaluatePresentationFrame(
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

    public synchronized RtScenePresentationGate.Decision evaluateCompletedFrameForTest(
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

    public synchronized RtScenePresentationGate.Decision evaluateCompletedFrameGenerationForTest(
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
            frozenEpoch = sharedFrameState.viewState().visibleSectionMembership();
            return evaluateFrozenEpoch(sharedFrameState.sectionKeys(), sceneReadiness);
        }
        return evaluateSectionSets(
                frameState,
                renderableSectionKeys,
                sharedFrameState.sectionKeys(),
                sceneReadiness
        );
    }

    public synchronized void commitPresentedFrame(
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

    public synchronized void commitPresentedFrameForTest(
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

    public synchronized void commitPresentedFrameGenerationForTest(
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
        if (frozenEpoch.isEmpty()) {
            frozenEpoch = selectForegroundSections(frameState, renderableKeys, effectiveRenderDistance());
        }
        return evaluateFrozenEpoch(sharedFrameSectionKeys, sceneReadiness);
    }

    public synchronized Set<SectionKey> frozenSectionKeys() {
        return frozenEpoch;
    }

    /* Package-visible diagnostic/test view of persistent scene ownership. */
    public synchronized Set<SectionKey> bootstrapResidentSectionKeys() {
        return bootstrapResidentWorkset;
    }

    /* Package-visible only to verify that prewarm ownership cannot leak into presentation. */
    public synchronized Set<SectionKey> prewarmSectionKeys() {
        return prewarmGeneration;
    }

    public synchronized Set<SectionKey> committedFrontSectionKeys() {
        return committedFrontSectionKeys;
    }

    /** Allocation-free column membership for dynamic primitives that share this front's coverage. */
    public synchronized boolean committedFrontContainsChunk(int chunkX, int chunkZ) {
        return committedFrontSectionKeys.containsChunk(chunkX, chunkZ);
    }

    /**
     * Returns the small source set that must survive dense-cache pressure.
     *
     * <p>The committed front already has bound BLAS/TLAS ownership, so retaining
     * all of its voxel snapshots competes directly with the additions needed to
     * complete the next atomic successor. At the 4096-source limit that left a
     * few successor additions without a snapshot, CPU work or native work, and
     * permanently held the old front. Protect only the successor delta while it
     * is in flight; once it commits, those additions are represented by the
     * bound front and no longer need dense source retention.</p>
     */
    public synchronized Set<SectionKey> retainedSourceSectionKeys(boolean firstWorldFrontPending) {
        if (firstWorldFrontPending) {
            /* An unsealed authoritative frustum is not yet a finite source transaction. */
            return frozenEpoch.isEmpty() ? Set.of() : frozenEpoch;
        }
        if (!successorGenerationSectionKeys.isEmpty()) {
            if (retainedSourceSuccessorIdentity != successorGenerationSectionKeys
                    || retainedSourceCommittedIdentity != committedFrontSectionKeys
                    || retainedSourceResolvedEmptyIdentity != resolvedEmptySuccessorSectionKeys) {
                retainedSourceMembershipBuilder.reset(successorGenerationSectionKeys.size());
                for (SectionKey key : successorGenerationSectionKeys) {
                    if (!committedFrontSectionKeys.contains(key)
                            && !resolvedEmptySuccessorSectionKeys.contains(key)) {
                        retainedSourceMembershipBuilder.add(key);
                    }
                }
                retainedSourcePublication = retainedSourceMembershipBuilder.buildCanonical(retainedSourcePublication);
                retainedSourceSuccessorIdentity = successorGenerationSectionKeys;
                retainedSourceCommittedIdentity = committedFrontSectionKeys;
                retainedSourceResolvedEmptyIdentity = resolvedEmptySuccessorSectionKeys;
            }
            return retainedSourcePublication;
        }
        return committedFrontSectionKeys;
    }

    /**
     * Consumes the only authoritative evidence that a section lifetime ended.
     *
     * <p>{@link SectionMeshCache} is intentionally absent from this boundary:
     * it is an asynchronous product cache and a key can be absent there while
     * its CPU mesh or BLAS is still in flight.  In contrast, a committed
     * {@link SceneUpdateBatch} removal/unload originates in Minecraft's chunk
     * lifetime path.  Keep an explicit fence until no presented shared frame
     * contains the retired key, so an old TLAS image cannot resurrect terrain
     * after the owning Minecraft section has gone away.</p>
     */
    public synchronized void observeExplicitWorldRemovals(
            Set<SectionKey> removedSections,
            Set<ChunkKey> unloadedChunks,
            SceneDatabase.RemovalProvenance removalProvenance
    ) {
        Objects.requireNonNull(removedSections, "removedSections");
        Objects.requireNonNull(unloadedChunks, "unloadedChunks");
        Objects.requireNonNull(removalProvenance, "removalProvenance");
        if (removedSections.isEmpty() && unloadedChunks.isEmpty()) {
            return;
        }

        LinkedHashSet<SectionKey> retired = new LinkedHashSet<>(removedSections);
        collectSectionsForUnloadedChunks(retired, unloadedChunks, frozenEpoch);
        collectSectionsForUnloadedChunks(retired, unloadedChunks, bootstrapResidentWorkset);
        collectSectionsForUnloadedChunks(retired, unloadedChunks, committedFrontSectionKeys);
        collectSectionsForUnloadedChunks(retired, unloadedChunks, successorGenerationSectionKeys);
        if (retired.isEmpty()) {
            return;
        }

        LinkedHashSet<SectionKey> nextInvalidated = new LinkedHashSet<>(invalidatedSectionKeys);
        nextInvalidated.addAll(retired);
        publishInvalidatedSections(Set.copyOf(nextInvalidated));
        clearSettledSuccessorAuthority();
        frozenEpoch = withoutSections(frozenEpoch, retired);
        bootstrapResidentWorkset = withoutSections(bootstrapResidentWorkset, retired);
        loadingCandidate = withoutSections(loadingCandidate, retired);
        prewarmGeneration = withoutSections(prewarmGeneration, retired);
        successorGenerationSectionKeys = PackedSectionMembership.copyOf(
                withoutSections(successorGenerationSectionKeys, retired)
        );
        successorPresentationSectionKeys = PackedSectionMembership.copyOf(
                withoutSections(successorPresentationSectionKeys, retired)
        );
        resolvedEmptySuccessorSectionKeys = PackedSectionMembership.copyOf(
                withoutSections(resolvedEmptySuccessorSectionKeys, retired)
        );
        successorTopologyDirty = true;
        successorTopologySnapshotRevision = -1L;
        completedBootstrapRenderableRevisions.keySet().removeAll(retired);
        MCVulkanRT.LOGGER.info(
                "rt foreground input: T={}ms, edge=explicitWorldRemoval, removedSections={}, unloadedChunks={}, retiredTrackedSections={}, frozenSections={}, committedSections={}, invalidatedSections={}, retiredFingerprint=0x{}, removalProvenance={}",
                RtTakeoverTimeline.elapsedMillis(),
                removedSections.size(),
                unloadedChunks.size(),
                retired.size(),
                frozenEpoch.size(),
                committedFrontSectionKeys.size(),
                invalidatedSectionKeys.size(),
                Long.toUnsignedString(keyFingerprint(retired), 16),
                removalProvenance.asLogFragment()
        );
    }

    public synchronized long committedFrontViewRevision() {
        return committedFrontViewRevision;
    }

    /**
     * The native TLAS scheduler must use the same immutable ownership set that
     * authorized the currently presented shared frame. Minecraft may continue
     * publishing successor visible sections, but those belong to streaming
     * work until a complete successor replaces this front atomically.
     */
    public synchronized Set<SectionKey> nativeFrontSectionKeys() {
        if (!committedFrontSectionKeys.isEmpty()) {
            return withoutSections(committedFrontSectionKeys, invalidatedSectionKeys);
        }
        if (!frozenEpoch.isEmpty()) {
            return withoutSections(frozenEpoch, invalidatedSectionKeys);
        }
        return withoutSections(prewarmGeneration, invalidatedSectionKeys);
    }

    /* Test-only entry point: production evidence always arrives in a commit plan. */
    public synchronized void observeExplicitWorldRemovalsForTest(
            Set<SectionKey> removedSections,
            Set<ChunkKey> unloadedChunks
    ) {
        observeExplicitWorldRemovals(
                removedSections,
                unloadedChunks,
                new SceneDatabase.RemovalProvenance(0L, 0L, 0L, 0L, 0L, 0L)
        );
    }

    /**
     * Returns the causal snapshot for the current presentation attempt. It is
     * intentionally in-memory; the smoke flight recorder decides when a hold
     * warrants emitting it so diagnostics never perturb normal frame pacing.
     */
    public synchronized CommittedFrontDiagnostic committedFrontDiagnostic() {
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
        /*
         * The frozen epoch proves terrain key coverage against the immutable
         * shared frame. Dynamic BLAS work is a successor-generation concern:
         * blocking the first terrain handoff on per-frame entity/weather
         * collection makes RT takeover impossible while the world is active.
         */
        float coverage = sharedCoverage(sharedFrameSectionKeys);
        if (!invalidatedSectionKeys.isEmpty()) {
            for (SectionKey key : invalidatedSectionKeys) {
                if (sharedFrameSectionKeys.contains(key)) {
                    return RtScenePresentationGate.Decision.rejected(MISSING_SHARED_SECTIONS_REASON, coverage);
                }
            }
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
        CandidateValidationPublication validation = validateCandidateGeneration(
                sharedFrameState.viewState(),
                renderableSectionKeys,
                sharedFrameState
        );
        if (!sceneReadiness.worldTlasReady()) {
            return RtScenePresentationGate.Decision.rejected(
                    RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON,
                    validation.survivingCoverage()
            );
        }
        if (!sceneReadiness.hasWorldInstances()) {
            return RtScenePresentationGate.Decision.rejected(
                    RtSceneReadiness.WORLD_TLAS_HAS_NO_WORLD_GEOMETRY_REASON,
                    validation.survivingCoverage()
            );
        }
        if (validation.removedCommittedSectionStillShared()) {
            return RtScenePresentationGate.Decision.rejected(
                    MISSING_SHARED_SECTIONS_REASON,
                    validation.survivingCoverage()
            );
        }

        if (validation.olderViewRevision()) {
            rememberCommittedFrontDiagnostic(
                    "olderViewRevision",
                    renderableSectionKeys,
                    sharedFrameState,
                    validation.survivingCommittedSections(),
                    Set.of()
            );
            logCommittedReject(
                    "olderViewRevision",
                    sharedFrameState,
                    renderableSectionKeys,
                    validation.survivingCommittedSections(),
                    Set.of()
            );
            return RtScenePresentationGate.Decision.rejected(MISSING_SHARED_SECTIONS_REASON, 0.0F);
        }
        if (!validation.allRequiredSectionsShared()) {
            rememberCommittedFrontDiagnostic(
                    "missingRequiredSharedSections",
                    renderableSectionKeys,
                    sharedFrameState,
                    validation.requiredSections(),
                    validation.missingRequiredSections()
            );
            logCommittedReject(
                    "missingRequiredSharedSections",
                    sharedFrameState,
                    renderableSectionKeys,
                    validation.requiredSections(),
                    validation.missingRequiredSections()
            );
            return RtScenePresentationGate.Decision.rejected(
                    MISSING_SHARED_SECTIONS_REASON,
                    validation.requiredCoverage()
            );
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
        Set<SectionKey> candidateVisibleSections = new HashSet<>(candidateViewState.visibleSectionKeys());
        Set<SectionKey> candidateMissingSections = new HashSet<>(candidateVisibleSections);
        candidateMissingSections.removeAll(sharedFrameState.sectionKeys());
        Set<SectionKey> candidateRenderableSections = new HashSet<>(candidateVisibleSections);
        candidateRenderableSections.retainAll(renderableSectionKeys);
        Set<SectionKey> candidateRenderableMissingSections = new HashSet<>(candidateRenderableSections);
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
        /*
         * Rejecting a stale or incomplete shared frame is the normal
         * fail-closed path, including during view changes.  Keep its full
         * causality vector available without presenting expected admission
         * control flow as a renderer warning in every stress/self-test run.
         */
        MCVulkanRT.LOGGER.info(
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

    private CandidateValidationPublication validateCandidateGeneration(
            RendererViewState candidateViewState,
            Set<SectionKey> renderableSectionKeys,
            RtCore.SharedFrameState sharedFrameState
    ) {
        Set<SectionKey> sharedFrameSectionKeys = sharedFrameState.sectionKeys();
        if (candidateValidationPublication.matches(
                candidateViewState,
                renderableSectionKeys,
                renderableSectionRevision,
                sharedFrameState,
                committedFrontSectionKeys,
                committedFrontViewRevision,
                invalidatedSectionKeys,
                invalidationGeneration,
                successorGenerationSectionKeys,
                successorPresentationSectionKeys,
                resolvedEmptySuccessorSectionKeys,
                successorTopologyResolved,
                successorTopologySnapshotRevision,
                successorGenerationViewRevision
        )) {
            return candidateValidationPublication;
        }

        Set<SectionKey> survivingCommittedSections = withoutSections(
                committedFrontSectionKeys,
                invalidatedSectionKeys
        );
        boolean removedCommittedSectionStillShared = false;
        for (SectionKey invalidated : invalidatedSectionKeys) {
            if (committedFrontSectionKeys.contains(invalidated)
                    && sharedFrameSectionKeys.contains(invalidated)) {
                removedCommittedSectionStillShared = true;
                break;
            }
        }

        boolean authoritativeCandidate = candidateViewState.authoritative()
                && !candidateViewState.visibleSectionKeys().isEmpty();
        boolean currentSuccessorTopology = successorTopologyResolved
                && candidateViewState.revision() == successorGenerationViewRevision;
        LinkedHashSet<SectionKey> knownEmpty = null;
        boolean successorComplete = authoritativeCandidate;
        if (authoritativeCandidate) {
            for (SectionKey section : candidateViewState.visibleSectionKeys()) {
                boolean empty = resolvedEmptySuccessorSectionKeys.contains(section)
                        || (currentSuccessorTopology
                        && successorGenerationSectionKeys.contains(section)
                        && !successorPresentationSectionKeys.contains(section));
                if (empty) {
                    if (knownEmpty == null) {
                        knownEmpty = new LinkedHashSet<>();
                    }
                    knownEmpty.add(section);
                } else if (!renderableSectionKeys.contains(section)
                        || !sharedFrameSectionKeys.contains(section)) {
                    successorComplete = false;
                }
            }
        }
        Set<SectionKey> knownEmptySections = knownEmpty == null ? Set.of() : Set.copyOf(knownEmpty);

        boolean currentSuccessorGeneration = currentSuccessorTopology
                && successorGenerationViewRevision >= committedFrontViewRevision
                && (candidateViewState.containsAllVisibleSections(successorGenerationSectionKeys)
                || sameMembership(successorPresentationSectionKeys, candidateViewState.visibleSectionKeys()));
        boolean successorEligible = currentSuccessorGeneration
                || (successorGenerationSectionKeys.isEmpty()
                && authoritativeCandidate
                && candidateViewState.revision() >= committedFrontViewRevision
                && successorComplete);
        boolean olderViewRevision = candidateViewState.authoritative()
                && candidateViewState.revision() < committedFrontViewRevision;
        Set<SectionKey> requiredSections;
        if (!candidateViewState.authoritative()) {
            requiredSections = survivingCommittedSections;
        } else if (olderViewRevision) {
            requiredSections = survivingCommittedSections;
        } else if (successorComplete) {
            requiredSections = withoutSections(
                    candidateViewState.visibleSectionKeySet(),
                    knownEmptySections
            );
        } else {
            requiredSections = survivingCommittedSections;
        }

        CoverageProof survivingCoverage = proveCoverage(survivingCommittedSections, sharedFrameSectionKeys);
        if (requiredSections == survivingCommittedSections
                && !survivingCoverage.complete()
                && canContractCommittedFrontForCurrentView(
                candidateViewState,
                committedFrontViewRevision,
                survivingCoverage.missingSections()
        )) {
            /*
             * The committed front is a presentation ownership generation, not
             * a lifetime authority. Once the current authoritative view no
             * longer references a previously-presented section, a later native
             * GPUScene publication is allowed to retire that primitive from
             * the front instead of permanently blocking presentation on a
             * section that no active stage can ever display again. This is the
             * same separation UE keeps between primitive lifetime, view
             * relevance, and the currently published GPUScene identity.
             */
            requiredSections = withoutSections(
                    survivingCommittedSections,
                    survivingCoverage.missingSections()
            );
        }
        CoverageProof requiredCoverage = requiredSections == survivingCommittedSections
                ? survivingCoverage
                : proveCoverage(requiredSections, sharedFrameSectionKeys);
        candidateValidationPublication = new CandidateValidationPublication(
                candidateViewState.visibleSectionMembership(),
                candidateViewState.revision(),
                candidateViewState.authoritative(),
                renderableSectionKeys,
                renderableSectionRevision,
                sharedFrameSectionKeys,
                sharedFrameState.sectionContentRevisions(),
                committedFrontSectionKeys,
                committedFrontViewRevision,
                invalidatedSectionKeys,
                invalidationGeneration,
                successorGenerationSectionKeys,
                successorPresentationSectionKeys,
                resolvedEmptySuccessorSectionKeys,
                successorTopologyResolved,
                successorTopologySnapshotRevision,
                successorGenerationViewRevision,
                survivingCommittedSections,
                knownEmptySections,
                requiredSections,
                survivingCoverage.coverage(),
                requiredCoverage.coverage(),
                requiredCoverage.complete(),
                requiredCoverage.missingSections(),
                removedCommittedSectionStillShared,
                olderViewRevision,
                successorComplete,
                successorEligible
        );
        candidateValidationBuildCount++;
        return candidateValidationPublication;
    }

    private boolean canContractCommittedFrontForCurrentView(
            RendererViewState candidateViewState,
            long committedViewRevision,
            Set<SectionKey> missingCommittedSections
    ) {
        if (!candidateViewState.authoritative()
                || candidateViewState.revision() < committedViewRevision
                || candidateViewState.revision() != authoritativeVisibleViewRevision
                || !sameMembership(
                candidateViewState.visibleSectionKeySet(),
                authoritativeVisibleSectionKeys
        )
                || missingCommittedSections.isEmpty()) {
            return false;
        }
        Set<SectionKey> candidateVisibleSections = candidateViewState.visibleSectionKeySet();
        for (SectionKey missing : missingCommittedSections) {
            if (candidateVisibleSections.contains(missing)) {
                return false;
            }
        }
        return true;
    }

    private static CoverageProof proveCoverage(
            Set<SectionKey> requiredSectionKeys,
            Set<SectionKey> availableSectionKeys
    ) {
        if (requiredSectionKeys.isEmpty()) {
            return CoverageProof.completeCoverage();
        }
        int matchedSections = 0;
        LinkedHashSet<SectionKey> missingSections = null;
        for (SectionKey key : requiredSectionKeys) {
            if (availableSectionKeys.contains(key)) {
                matchedSections++;
            } else {
                if (missingSections == null) {
                    missingSections = new LinkedHashSet<>();
                }
                missingSections.add(key);
            }
        }
        return new CoverageProof(
                matchedSections / (float) requiredSectionKeys.size(),
                missingSections == null,
                missingSections == null ? Set.of() : Set.copyOf(missingSections)
        );
    }

    public synchronized long candidateValidationBuildCountForTest() {
        return candidateValidationBuildCount;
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

        Set<SectionKey> previousCommittedFront = committedFrontSectionKeys;
        long previousCommittedViewRevision = committedFrontViewRevision;
        Set<SectionKey> sharedFrameSectionKeys = sharedFrameState.sectionKeys();
        RendererViewState candidateViewState = sharedFrameState.viewState();
        if (canReusePresentedFront(candidateViewState, renderableSectionKeys, sharedFrameState)) {
            return;
        }
        CandidateValidationPublication validation = validateCandidateGeneration(
                candidateViewState,
                renderableSectionKeys,
                sharedFrameState
        );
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
            currentForeground = withoutSections(frozenEpoch, invalidatedSectionKeys);
            if (currentForeground.isEmpty() || !sharedFrameSectionKeys.containsAll(currentForeground)) {
                throw new IllegalStateException(
                        "initial presented world frame must contain its complete frozen foreground epoch"
                );
            }
            committedCoverage = currentForeground;
            if (candidateViewState.authoritative()) {
                committedFrontViewRevision = candidateViewState.revision();
            }
        } else if (validation.successorEligible() && validation.successorComplete()) {
            currentForeground = validation.requiredSections();
            /*
             * evaluateCommittedFront validated this candidate against the
             * renderable snapshot belonging to the presented shared frame. The
             * cache may legitimately grow before this post-present bookkeeping
             * runs; retain only the candidate sections actually present in that
             * authorized frame and let the next view generation converge the
             * newly streamed sections.
             */
            if (!validation.allRequiredSectionsShared()) {
                throw new IllegalStateException(
                        "a successor generation may commit only with complete shared coverage"
                );
            }
            committedCoverage = currentForeground;
            committedFrontViewRevision = candidateViewState.revision();
            LinkedHashSet<SectionKey> resolvedEmpty = new LinkedHashSet<>(
                    successorGenerationSectionKeys
            );
            resolvedEmpty.removeAll(successorPresentationSectionKeys);
            if (!resolvedEmpty.isEmpty()) {
                resolvedEmpty.addAll(resolvedEmptySuccessorSectionKeys);
                resolvedEmptySuccessorSectionKeys = PackedSectionMembership.copyOf(resolvedEmpty);
            }
            successorGenerationSectionKeys = PackedSectionMembership.empty();
            successorPresentationSectionKeys = PackedSectionMembership.empty();
            successorTopologyResolved = false;
            successorTopologyDirty = false;
            successorTopologyDeltaObserved = false;
            successorTopologySnapshotRevision = -1L;
            successorGenerationViewRevision = -1L;
        } else {
            /*
             * A partial successor may have built some new sections, but it may
             * not leak them into the committed ownership set. The old front is
             * a complete descriptor/TLAS generation and is the only generation
             * presentation is allowed to retain until the successor is whole.
             */
            boolean committedGeometryWasRemoved = !Collections.disjoint(
                    committedFrontSectionKeys,
                    invalidatedSectionKeys
            );
            currentForeground = committedGeometryWasRemoved
                    ? withoutSections(committedFrontSectionKeys, invalidatedSectionKeys)
                    : committedFrontSectionKeys;
            if (committedGeometryWasRemoved
                    && (currentForeground.isEmpty() || !sharedFrameSectionKeys.containsAll(currentForeground))) {
                throw new IllegalStateException(
                        "a contraction generation may replace committed geometry only with complete shared coverage"
                );
            }
            committedCoverage = validation.survivingCoverage() == 1.0F
                    ? currentForeground
                    : intersection(currentForeground, sharedFrameSectionKeys);
        }
        if (committedCoverage.isEmpty()) {
            throw new IllegalStateException("presented world frame must retain foreground section coverage");
        }
        /*
         * A present occurs every frame but front ownership changes only when a
         * complete successor arrives or an explicit removal contracts it. Keep
         * the published immutable generation by identity on the stable path;
         * rebuilding its full key/revision maps was the dominant humongous
         * allocation source in the real-client JFR.
         */
        PackedSectionMembership nextCommittedFront = committedCoverage == committedFrontSectionKeys
                ? committedFrontSectionKeys
                : PackedSectionMembership.canonicalDistinct(
                        committedCoverage,
                        committedFrontSectionKeys
                );
        Map<SectionKey, Long> nextCommittedRevisions = revisionsFor(
                nextCommittedFront,
                sharedFrameState.sectionContentRevisions(),
                committedFrontSectionContentRevisions
        );
        committedFrontSectionKeys = nextCommittedFront;
        committedFrontSectionContentRevisions = nextCommittedRevisions;
        if (committedFrontSectionKeys != previousCommittedFront
                || committedFrontViewRevision != previousCommittedViewRevision) {
            clearSettledSuccessorAuthority();
        }
        lastPresentedRenderableSectionKeys = renderableSectionKeys;
        lastPresentedSharedFrameSectionKeys = sharedFrameSectionKeys;
        lastPresentedSharedFrameRevisions = sharedFrameState.sectionContentRevisions();
        lastPresentedCandidateViewRevision = candidateViewState.revision();
        /* Only a successful present may retire the explicit removal fence. */
        retireRemovalFenceAfterCoverage(sharedFrameSectionKeys);
    }

    /**
     * UE-style persistent scene fast path: a completed front may be reused
     * only when the exact renderer and shared-frame generations remain in
     * place.  Identity is intentional here. Equal-but-new sets take the full
     * validation path, so a producer ownership regression can never be hidden
     * by a hash collision or a stale revision counter.
     */
    private boolean canReusePresentedFront(
            RendererViewState candidateViewState,
            Set<SectionKey> renderableSectionKeys,
            RtCore.SharedFrameState sharedFrameState
    ) {
        return !committedFrontSectionKeys.isEmpty()
                && invalidatedSectionKeys.isEmpty()
                && candidateViewState.authoritative()
                && candidateViewState.revision() == committedFrontViewRevision
                && candidateViewState.revision() == lastPresentedCandidateViewRevision
                && renderableSectionKeys == lastPresentedRenderableSectionKeys
                && sharedFrameState.sectionKeys() == lastPresentedSharedFrameSectionKeys
                && sharedFrameState.sectionContentRevisions() == lastPresentedSharedFrameRevisions;
    }

    private static Map<SectionKey, Long> revisionsFor(
            Set<SectionKey> sectionKeys,
            Map<SectionKey, Long> sourceRevisions,
            Map<SectionKey, Long> previousRevisions
    ) {
        if (previousRevisions.size() == sectionKeys.size()) {
            boolean unchanged = true;
            for (SectionKey key : sectionKeys) {
                if (!previousRevisions.containsKey(key)
                        || SectionRevisionSnapshot.valueOrDefault(previousRevisions, key, Long.MIN_VALUE)
                        != SectionRevisionSnapshot.valueOrDefault(sourceRevisions, key, Long.MIN_VALUE)) {
                    unchanged = false;
                    break;
                }
            }
            if (unchanged) {
                return previousRevisions;
            }
        }
        return SectionRevisionSnapshot.select(sectionKeys, sourceRevisions, Long.MIN_VALUE);
    }

    private static boolean sameMembership(Set<SectionKey> existing, Set<SectionKey> candidate) {
        return existing == candidate || (existing.size() == candidate.size() && existing.containsAll(candidate));
    }

    private static boolean sameMembership(Set<SectionKey> existing, List<SectionKey> candidate) {
        return existing.size() == candidate.size() && existing.containsAll(candidate);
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
        Set<SectionKey> selected = new HashSet<>();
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
        LinkedHashSet<SectionKey> selected = new LinkedHashSet<>();
        List<SectionKey> prioritizedVisibleSections = new ArrayList<>(authoritativeVisibleSectionKeys);
        prioritizedVisibleSections.sort(Comparator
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
        LinkedHashSet<SectionKey> selected = new LinkedHashSet<>();
        sectionKeys.stream()
                .sorted(Comparator
                        .comparingLong((SectionKey key) -> sectionDistanceSquared(key, camera))
                        .thenComparingInt(SectionKey::x)
                        .thenComparingInt(SectionKey::y)
                        .thenComparingInt(SectionKey::z))
                .filter(key -> Math.abs((long) key.x() - camera.x()) <= renderDistanceSections)
                .filter(key -> Math.abs((long) key.z() - camera.z()) <= renderDistanceSections)
                .forEach(selected::add);
        return Set.copyOf(selected);
    }

    /**
     * Creates a bounded near-field first front while the loading screen still
     * covers the world. The complete Minecraft frustum remains a successor
     * generation, so first presentation is not blocked on a 32-chunk rebuild.
     */
    private static Set<SectionKey> selectInitialFrontSections(
            RendererFrameState frameState,
            Set<SectionKey> sectionKeys
    ) {
        CameraSection camera = CameraSection.from(frameState);
        LinkedHashSet<SectionKey> selected = new LinkedHashSet<>();
        sectionKeys.stream()
                .sorted(Comparator
                        .comparingLong((SectionKey key) -> sectionDistanceSquared(key, camera))
                        .thenComparingInt(SectionKey::x)
                        .thenComparingInt(SectionKey::y)
                        .thenComparingInt(SectionKey::z))
                .limit(INITIAL_FRONT_MAX_SECTIONS)
                .forEach(selected::add);
        return Set.copyOf(selected);
    }

    private void reconcileAuthoritativeVisibleGeneration() {
        if (authoritativeVisibleSectionKeys.isEmpty()) {
            return;
        }
        /*
         * Minecraft's visibility graph publishes an initial camera-local
         * frustum, then continues replacing that graph in background after
         * LevelLoadingScreen is allowed to close.  The initial publication is
         * therefore the only finite, immutable generation available to the
         * first RT TLAS transaction. Treating every later expansion as a new
         * first generation turns that finite transaction into a moving target
         * and prevents RT from ever taking ownership.
         *
         * UE-style stable scene ownership applies before and after the commit:
         * the sealed initial generation builds independently, and later
         * frusta enter the successor stream only after it is bound. They must
         * never mutate the in-flight first front.
         */
        if (!committedFrontSectionKeys.isEmpty()) {
            /*
             * The incoming visible set can change many times per rendered
             * frame while Minecraft streams.  Emitting it here made smoke
             * spend measurable time formatting duplicate I/O and still did
             * not prove successor coverage. RendererCore emits one bounded
             * cross-layer state vector per second instead.
             */
            return;
        }
        if (frozenEpoch.isEmpty()) {
            if (initialViewSettlementRequired && !initialViewSettled) {
                return;
            }
            /* The authority overload guarantees immutable membership; preserve its packed identity. */
            frozenEpoch = authoritativeVisibleSectionKeys;
            loadingCandidate = frozenEpoch;
            loadingCandidateObserved = true;
            publishInvalidatedSections(Set.of());
            MCVulkanRT.LOGGER.info(
                    "rt foreground input: T={}ms, edge=firstVisualGenerationSealed, source=levelExtractorVisibleGeneration, viewRevision={}, sections={}, fingerprint=0x{}, prewarmSections={}, prewarmFingerprint=0x{}",
                    RtTakeoverTimeline.elapsedMillis(),
                    authoritativeVisibleViewRevision,
                    frozenEpoch.size(),
                    Long.toUnsignedString(keyFingerprint(frozenEpoch), 16),
                    prewarmGeneration.size(),
                    Long.toUnsignedString(keyFingerprint(prewarmGeneration), 16)
            );
            return;
        }
        if (!authoritativeVisibleSectionKeys.equals(frozenEpoch)) {
            /*
             * LevelRenderer.clearVisibleSections() deliberately replaces this
             * list on every frustum recomputation. It is not a scene-lifetime
             * event. Replacing the first RT front here creates a moving target:
             * every camera turn waits on a different CPU/BLAS backlog, so no
             * complete shared frame can ever reach presentation.
             *
             * Preserve the sealed first transaction. The new snapshot is
             * already admitted into bootstrapResidentWorkset, so section work
             * is not lost; after atomic first presentation the successor path
             * owns view replacement. This matches UE GPUScene retaining
             * persistent primitive slots while view collectors change.
             */
            recordInitialFrontSuccessorObserved(frozenEpoch, authoritativeVisibleSectionKeys);
        }
    }

    /**
     * Logs that a larger Minecraft frustum has been observed after the finite
     * initial generation was sealed. The record is diagnostic-only: successor
     * work remains separate until the initial descriptor/TLAS generation has
     * completed and been presented atomically.
     */
    private void recordInitialFrontSuccessorObserved(
            Set<SectionKey> previousEpoch,
            Set<SectionKey> currentEpoch
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long previousFingerprint = keyFingerprint(previousEpoch);
        long currentFingerprint = keyFingerprint(currentEpoch);
        long signature = previousFingerprint;
        signature = signature * 31L + currentFingerprint;
        signature = signature * 31L + authoritativeVisibleViewRevision;
        signature = signature * 31L + pendingBridgeChunkKeys.size();
        signature = signature * 31L + pendingBridgeSectionKeys.size();
        if (signature == lastInitialFrontSuccessorDiagnosticSignature) {
            return;
        }
        lastInitialFrontSuccessorDiagnosticSignature = signature;
        MCVulkanRT.LOGGER.info(
                "rt foreground sealed-initial successor observed: T={}ms, viewRevision={}, frameSequence={}, sealedSections={}, sealedFingerprint=0x{}, successorObservedSections={}, successorObservedFingerprint=0x{}, committedFrontSections={}, committedFrontFingerprint=0x{}, pendingBridgeChunks={}, pendingBridgeSections={}, firstWorldFrontPending={}, loadingCandidateObserved={}, renderableRevision={}",
                RtTakeoverTimeline.elapsedMillis(),
                authoritativeVisibleViewRevision,
                authoritativeVisibleFrameSequence,
                previousEpoch.size(),
                Long.toUnsignedString(previousFingerprint, 16),
                currentEpoch.size(),
                Long.toUnsignedString(currentFingerprint, 16),
                committedFrontSectionKeys.size(),
                Long.toUnsignedString(keyFingerprint(committedFrontSectionKeys), 16),
                pendingBridgeChunkKeys.size(),
                pendingBridgeSectionKeys.size(),
                committedFrontSectionKeys.isEmpty(),
                loadingCandidateObserved,
                renderableSectionRevision
        );
    }

    private void recordSmokeInitialEpochRebase(
            Set<SectionKey> previousEpoch,
            Set<SectionKey> currentEpoch,
            CameraSection currentCamera
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        if (smokeRebaseWindowStartNanos == 0L) {
            smokeRebaseWindowStartNanos = now;
        }
        int retained = 0;
        for (SectionKey key : previousEpoch) {
            if (currentEpoch.contains(key)) {
                retained++;
            }
        }
        smokeRebases++;
        smokeRebasePreviousSections += previousEpoch.size();
        smokeRebaseCurrentSections += currentEpoch.size();
        smokeRebaseRetainedSections += retained;
        smokeRebaseEnteredSections += currentEpoch.size() - retained;
        smokeRebaseExitedSections += previousEpoch.size() - retained;
        smokeLatestRebaseCamera = currentCamera;
        if (now - smokeRebaseWindowStartNanos < 1_000_000_000L) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt smoke aggregate: T={}ms, aggregate=initialForegroundEpoch, windowMs={}, rebases={}, previousSections={}, currentSections={}, retainedSections={}, enteredSections={}, exitedSections={}, latestCameraSection={}",
                RtTakeoverTimeline.elapsedMillis(),
                (now - smokeRebaseWindowStartNanos) / 1_000_000L,
                smokeRebases,
                smokeRebasePreviousSections,
                smokeRebaseCurrentSections,
                smokeRebaseRetainedSections,
                smokeRebaseEnteredSections,
                smokeRebaseExitedSections,
                smokeLatestRebaseCamera
        );
        smokeRebaseWindowStartNanos = now;
        smokeRebases = 0L;
        smokeRebasePreviousSections = 0L;
        smokeRebaseCurrentSections = 0L;
        smokeRebaseRetainedSections = 0L;
        smokeRebaseEnteredSections = 0L;
        smokeRebaseExitedSections = 0L;
    }

    private static long sectionDistanceSquared(SectionKey key, CameraSection camera) {
        long dx = (long) key.x() - camera.x();
        long dy = (long) key.y() - camera.y();
        long dz = (long) key.z() - camera.z();
        return dx * dx + dy * dy + dz * dz;
    }

    private static boolean strictSuperset(Set<SectionKey> candidate, Set<SectionKey> baseline) {
        return candidate.size() > baseline.size() && candidate.containsAll(baseline);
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
        if (!frozenEpoch.isEmpty() || (initialViewSettlementRequired && !initialViewSettled)) {
            return;
        }
        SectionMeshCache.RenderableSectionsSnapshot renderableSections =
                sectionMeshCache.snapshotKnownRenderableSections();
        renderableSectionRevision = renderableSections.revision();
        Set<SectionKey> renderableKeys = renderableSections.sectionKeys();
        if (!authoritativeVisibleSectionKeys.isEmpty()) {
            /*
             * Retain all sources admitted while this camera section's frustum
             * expanded. This is the Minecraft equivalent of UE's persistent
             * primitive slots: a first RT front may not discard previously
             * required visible geometry merely because a later view list moved.
             */
            frozenEpoch = bootstrapResidentWorkset.isEmpty()
                    ? authoritativeVisibleSectionKeys
                    : bootstrapResidentWorkset;
            loadingCandidate = frozenEpoch;
            loadingCandidateObserved = true;
            logFrozenFallback("authoritativeVisibleGeneration");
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
        if (hasUnrepresentedPendingBridgeFrozenWork(sharedFrameSectionRevisions.keySet())) {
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

    /**
     * Bridge work is an upstream scheduling notification, not a content
     * revision. It may remain queued after the immutable candidate has already
     * absorbed that section. Only a bridge key absent from the candidate frame
     * can prove a potential terrain hole; rejecting an already-represented key
     * permanently starves RT takeover while Minecraft streams its successor.
     */
    private boolean hasUnrepresentedPendingBridgeFrozenWork(Set<SectionKey> sharedFrameSectionKeys) {
        Objects.requireNonNull(sharedFrameSectionKeys, "sharedFrameSectionKeys");
        if (pendingBridgeSectionsRequireCandidateDeferral(
                frozenEpoch,
                pendingBridgeSectionKeys,
                sharedFrameSectionKeys
        )) {
            for (SectionKey key : frozenEpoch) {
                if (!pendingBridgeSectionKeys.contains(key) || sharedFrameSectionKeys.contains(key)) {
                    continue;
                }
                MCVulkanRT.LOGGER.info(
                        "rt foreground bridge pending blocks candidate: section={}, frozenSections={}, bridgePendingSections={}, sharedSections={}",
                        key,
                        frozenEpoch.size(),
                        pendingBridgeSectionKeys.size(),
                        sharedFrameSectionKeys.size()
                );
                return true;
            }
        }
        return false;
    }

    public static boolean pendingBridgeSectionsRequireCandidateDeferral(
            Set<SectionKey> frozenSectionKeys,
            Set<SectionKey> pendingBridgeSectionKeys,
            Set<SectionKey> sharedFrameSectionKeys
    ) {
        Objects.requireNonNull(frozenSectionKeys, "frozenSectionKeys");
        Objects.requireNonNull(pendingBridgeSectionKeys, "pendingBridgeSectionKeys");
        Objects.requireNonNull(sharedFrameSectionKeys, "sharedFrameSectionKeys");
        for (SectionKey key : frozenSectionKeys) {
            if (pendingBridgeSectionKeys.contains(key) && !sharedFrameSectionKeys.contains(key)) {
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
        Map<SectionKey, Long> revisions = new LinkedHashMap<>();
        for (SectionKey key : keys) {
            revisions.put(key, 0L);
        }
        return Map.copyOf(revisions);
    }

    private static Map<SectionKey, Long> nextRevisions(Set<SectionKey> keys) {
        Map<SectionKey, Long> revisions = new LinkedHashMap<>();
        for (SectionKey key : keys) {
            revisions.put(key, 1L);
        }
        return Map.copyOf(revisions);
    }

    private static Map<SectionKey, Integer> directContentFlags(Set<SectionKey> keys) {
        Map<SectionKey, Integer> flags = new LinkedHashMap<>();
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
        LinkedHashSet<SectionKey> overlap = new LinkedHashSet<>();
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
            if (!Collections.disjoint(visibleKeys, pendingBridgeSectionKeys)
                    || !Collections.disjoint(visibleKeys, pendingTerrainSectionKeys)) {
                return true;
            }
            Set<ChunkKey> visibleChunks = new HashSet<>();
            for (SectionKey visibleKey : visibleKeys) {
                visibleChunks.add(visibleKey.chunkKey());
            }
            if (!Collections.disjoint(visibleChunks, pendingBridgeChunkKeys)) {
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

    private boolean initialViewQuiescent() {
        return initialViewQuiescent(lastAuthoritativeVisibleChangeNanos, System.nanoTime());
    }

    public static boolean initialViewQuiescent(long lastChangeNanos, long nowNanos) {
        return lastChangeNanos > 0L
                && nowNanos >= lastChangeNanos
                && nowNanos - lastChangeNanos >= INITIAL_VIEW_QUIESCENCE_NANOS;
    }

    public static boolean initialViewReadyForSealing(
            boolean loadingScreenActive,
            boolean candidateEmpty,
            boolean viewQuiescent
    ) {
        /*
         * Loading-screen closure is Minecraft's explicit lifecycle boundary.
         * Once it closes, delaying the first bounded RT front for another
         * quiescence window makes takeover depend on unrelated frustum-growth
         * timing. Later growth is successor work; the presentation gate still
         * proves that this finite candidate is complete before it is shown.
         * While loading is visible we retain settling to reject tiny,
         * speculative candidates.
         */
        return !candidateEmpty && (!loadingScreenActive || viewQuiescent);
    }

    /**
     * Minecraft rotates a valid frustum whenever the player turns. During
     * initial loading only a sparse or materially expanding graph must restart
     * the first-front timer; treating every small yaw delta as a new world
     * generation starves RT takeover indefinitely under dynamic movement.
     */
    public static boolean initialSettlementNeedsReset(int previousSections, int currentSections) {
        if (previousSections < 0 || currentSections < 0) {
            throw new IllegalArgumentException("initial view section counts must not be negative");
        }
        if (currentSections < MIN_INITIAL_SETTLED_SECTIONS || previousSections == 0) {
            return true;
        }
        int delta = Math.abs(currentSections - previousSections);
        int materialDelta = Math.max(
                MIN_INITIAL_SETTLEMENT_SECTION_DELTA,
                Math.max(previousSections, currentSections) / 8
        );
        return delta >= materialDelta;
    }

    private void resetForCamera(CameraSection currentCameraSection) {
        cameraSection = Objects.requireNonNull(currentCameraSection, "currentCameraSection");
        visibleSectionsCamera = null;
        visibleSectionKeys = List.of();
        authoritativeVisibleSectionKeys = Set.of();
        /*
         * Visible membership and its revision form one camera-local authority
         * snapshot.  Retaining the old revision after clearing membership lets
         * captureSuccessorGeneration() mistake the empty set for the current
         * RendererViewState: once the preserved in-flight successor commits,
         * no next batch is captured and build priority falls back to the small
         * frozen first front until Minecraft publishes another frustum.
         *
         * Invalidate the complete snapshot atomically. The immutable successor
         * itself remains untouched below, while the next transaction may safely
         * fall back to latestRendererView until the moved camera publishes its
         * first authoritative visible set.
         */
        authoritativeVisibleViewRevision = -1L;
        authoritativeVisibleFrameSequence = 0L;
        clearSettledSuccessorAuthority();
        clearSourcePreparationCache();
        if (frozenEpoch.isEmpty()) {
            resetHandoff();
        } else {
            pendingBridgeChunkKeys = Set.of();
            pendingBridgeSectionKeys = Set.of();
            /*
             * Camera motion changes admission priority only after the current
             * successor commits. Marking the in-flight transaction for retarget
             * made every newer view revision supersede an already complete
             * shared frame before presentation could publish it. The immutable
             * successor must therefore remain untouched here; explicit world
             * removals still contract it through their dedicated lifetime path.
             */
        }
    }

    private void clearSettledSuccessorAuthority() {
        settledSuccessorAuthorityViewRevision = -1L;
        settledSuccessorCommittedFront = Set.of();
    }

    private void clearSourcePreparationCache() {
        sourcePreparationSectionKeys = PackedSectionMembership.empty();
        sourcePreparationAuthorityIdentity = PackedSectionMembership.empty();
        sourcePreparationCameraValid = false;
        sourcePreparationCameraSectionX = 0;
        sourcePreparationCameraSectionY = 0;
        sourcePreparationCameraSectionZ = 0;
        sourcePreparationFirstWorldFrontPending = false;
        sourcePreparationCommittedFrontIdentity = Set.of();
        sourcePreparationSuccessorIdentity = Set.of();
        sourcePreparationResolvedEmptyIdentity = Set.of();
        sourcePreparationInvalidatedIdentity = Set.of();
    }

    private void resetHandoff() {
        prewarmGeneration = Set.of();
        bootstrapResidentWorkset = Set.of();
        bootstrapResidentGenerationRevision = -1L;
        loadingCandidate = Set.of();
        frozenEpoch = Set.of();
        completedBootstrapRenderableRevisions.clear();
        publishInvalidatedSections(Set.of());
        loadingCandidateObserved = false;
        initialViewSettled = false;
        lastAuthoritativeVisibleChangeNanos = 0L;
        renderableSectionRevision = -1L;
        lastCandidateLogSignature = Long.MIN_VALUE;
        lastBootstrapGenerationDiagnosticSignature = Long.MIN_VALUE;
        lastCommittedRejectSignature = Long.MIN_VALUE;
        lastPendingFrozenDiagnosticSignature = Long.MIN_VALUE;
        lastInitialFrontSuccessorDiagnosticSignature = Long.MIN_VALUE;
        authoritativeVisibleViewRevision = -1L;
        authoritativeVisibleFrameSequence = 0L;
        clearSourcePreparationCache();
    }

    private void accumulateBootstrapResidentWorkset(Set<SectionKey> observedVisibleSet, long viewRevision) {
        if (!committedFrontSectionKeys.isEmpty() || observedVisibleSet.isEmpty()) {
            return;
        }
        LinkedHashSet<SectionKey> next = new LinkedHashSet<>(bootstrapResidentWorkset);
        if (!next.addAll(observedVisibleSet)) {
            return;
        }
        int previousSize = bootstrapResidentWorkset.size();
        bootstrapResidentWorkset = Set.copyOf(next);
        bootstrapResidentGenerationRevision = Math.max(
                bootstrapResidentGenerationRevision + 1L,
                Math.max(0L, viewRevision)
        );
        if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            MCVulkanRT.LOGGER.info(
                    "rt foreground input: T={}ms, edge=bootstrapResidentWorksetExpanded, residentGeneration={}, previousSections={}, observedSections={}, residentSections={}, addedSections={}, observedFingerprint=0x{}, residentFingerprint=0x{}",
                    RtTakeoverTimeline.elapsedMillis(),
                    bootstrapResidentGenerationRevision,
                    previousSize,
                    observedVisibleSet.size(),
                    bootstrapResidentWorkset.size(),
                    bootstrapResidentWorkset.size() - previousSize,
                    Long.toUnsignedString(keyFingerprint(observedVisibleSet), 16),
                    Long.toUnsignedString(keyFingerprint(bootstrapResidentWorkset), 16)
            );
        }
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
        HashSet<SectionKey> overlap = new HashSet<>(left);
        overlap.retainAll(right);
        return Set.copyOf(overlap);
    }

    private static Set<SectionKey> withoutSections(Set<SectionKey> source, Set<SectionKey> excluded) {
        if (source.isEmpty() || excluded.isEmpty()) {
            return source;
        }
        boolean overlaps = false;
        for (SectionKey key : excluded) {
            if (source.contains(key)) {
                overlaps = true;
                break;
            }
        }
        if (!overlaps) {
            return source;
        }
        LinkedHashSet<SectionKey> retained = new LinkedHashSet<>(source);
        retained.removeAll(excluded);
        return Set.copyOf(retained);
    }

    private static void collectSectionsForUnloadedChunks(
            Set<SectionKey> target,
            Set<ChunkKey> unloadedChunks,
            Set<SectionKey> candidates
    ) {
        if (unloadedChunks.isEmpty() || candidates.isEmpty()) {
            return;
        }
        for (SectionKey candidate : candidates) {
            if (unloadedChunks.contains(candidate.chunkKey())) {
                target.add(candidate);
            }
        }
    }

    /** Retires only the removal fence proven absent from the presented frame. */
    private void retireRemovalFenceAfterCoverage(Set<SectionKey> sharedFrameSectionKeys) {
        if (invalidatedSectionKeys.isEmpty()
                || !Collections.disjoint(sharedFrameSectionKeys, invalidatedSectionKeys)) {
            return;
        }
        publishInvalidatedSections(Set.of());
    }

    private void publishInvalidatedSections(Set<SectionKey> nextInvalidatedSectionKeys) {
        Objects.requireNonNull(nextInvalidatedSectionKeys, "nextInvalidatedSectionKeys");
        if (invalidatedSectionKeys == nextInvalidatedSectionKeys
                || invalidatedSectionKeys.equals(nextInvalidatedSectionKeys)) {
            return;
        }
        invalidatedSectionKeys = nextInvalidatedSectionKeys;
        invalidationGeneration++;
    }

    public synchronized void reset() {
        cameraSection = null;
        visibleSectionsCamera = null;
        visibleSectionKeys = List.of();
        authoritativeVisibleSectionKeys = Set.of();
        resetHandoff();
        renderDistanceSections = 0;
        pendingBridgeChunkKeys = Set.of();
        pendingBridgeSectionKeys = Set.of();
        committedFrontSectionKeys = PackedSectionMembership.empty();
        successorGenerationSectionKeys = PackedSectionMembership.empty();
        successorPresentationSectionKeys = PackedSectionMembership.empty();
        resolvedEmptySuccessorSectionKeys = PackedSectionMembership.empty();
        successorTopologyResolved = false;
        successorTopologyDirty = false;
        successorTopologyDeltaObserved = false;
        successorTopologySnapshotRevision = -1L;
        successorGenerationViewRevision = -1L;
        clearSettledSuccessorAuthority();
        committedFrontSectionContentRevisions = Map.of();
        committedFrontViewRevision = -1L;
        lastPresentedRenderableSectionKeys = Set.of();
        lastPresentedSharedFrameSectionKeys = Set.of();
        lastPresentedSharedFrameRevisions = Map.of();
        lastPresentedCandidateViewRevision = -1L;
        candidateValidationPublication = CandidateValidationPublication.unavailable();
        lastCommittedFrontDiagnostic = CommittedFrontDiagnostic.unavailable();
    }

    private record CoverageProof(
            float coverage,
            boolean complete,
            Set<SectionKey> missingSections
    ) {
        private static final CoverageProof COMPLETE = new CoverageProof(1.0F, true, Set.of());

        private CoverageProof {
            Objects.requireNonNull(missingSections, "missingSections");
            if (complete != missingSections.isEmpty()) {
                throw new IllegalArgumentException("coverage completeness must match missing membership");
            }
        }

        private static CoverageProof completeCoverage() {
            return COMPLETE;
        }
    }

    /**
     * Immutable proof that one candidate renderer generation can (or cannot)
     * replace the committed foreground generation. References in the key are
     * deliberate: equal-but-new producer publications are revalidated, so a
     * stale revision or hash collision can never authorize presentation. The
     * dispatch sequence is deliberately absent: it advances for a fresh GPU
     * frame even when both immutable membership and content-revision
     * publications are retained, and therefore cannot alter this set proof.
     */
    private record CandidateValidationPublication(
            PackedSectionMembership candidateMembership,
            long candidateViewRevision,
            boolean candidateAuthoritative,
            Set<SectionKey> renderableSections,
            long renderableRevision,
            Set<SectionKey> sharedSections,
            Map<SectionKey, Long> sharedRevisions,
            Set<SectionKey> committedSections,
            long committedViewRevision,
            Set<SectionKey> invalidatedSections,
            long invalidationGeneration,
            PackedSectionMembership successorGeneration,
            PackedSectionMembership successorPresentation,
            PackedSectionMembership resolvedEmptySections,
            boolean successorTopologyResolved,
            long successorTopologyRevision,
            long successorViewRevision,
            Set<SectionKey> survivingCommittedSections,
            Set<SectionKey> knownEmptySections,
            Set<SectionKey> requiredSections,
            float survivingCoverage,
            float requiredCoverage,
            boolean allRequiredSectionsShared,
            Set<SectionKey> missingRequiredSections,
            boolean removedCommittedSectionStillShared,
            boolean olderViewRevision,
            boolean successorComplete,
            boolean successorEligible
    ) {
        private static final CandidateValidationPublication UNAVAILABLE =
                new CandidateValidationPublication(
                        PackedSectionMembership.empty(),
                        -1L,
                        false,
                        Set.of(),
                        -1L,
                        Set.of(),
                        Map.of(),
                        Set.of(),
                        -1L,
                        Set.of(),
                        -1L,
                        PackedSectionMembership.empty(),
                        PackedSectionMembership.empty(),
                        PackedSectionMembership.empty(),
                        false,
                        -1L,
                        -1L,
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        0.0F,
                        0.0F,
                        false,
                        Set.of(),
                        false,
                        false,
                        false,
                        false
                );

        private CandidateValidationPublication {
            Objects.requireNonNull(candidateMembership, "candidateMembership");
            Objects.requireNonNull(renderableSections, "renderableSections");
            Objects.requireNonNull(sharedSections, "sharedSections");
            Objects.requireNonNull(sharedRevisions, "sharedRevisions");
            Objects.requireNonNull(committedSections, "committedSections");
            Objects.requireNonNull(invalidatedSections, "invalidatedSections");
            Objects.requireNonNull(successorGeneration, "successorGeneration");
            Objects.requireNonNull(successorPresentation, "successorPresentation");
            Objects.requireNonNull(resolvedEmptySections, "resolvedEmptySections");
            Objects.requireNonNull(survivingCommittedSections, "survivingCommittedSections");
            Objects.requireNonNull(knownEmptySections, "knownEmptySections");
            Objects.requireNonNull(requiredSections, "requiredSections");
            Objects.requireNonNull(missingRequiredSections, "missingRequiredSections");
        }

        private static CandidateValidationPublication unavailable() {
            return UNAVAILABLE;
        }

        private boolean matches(
                RendererViewState candidateViewState,
                Set<SectionKey> renderableSectionKeys,
                long currentRenderableRevision,
                RtCore.SharedFrameState sharedFrameState,
                Set<SectionKey> currentCommittedSections,
                long currentCommittedViewRevision,
                Set<SectionKey> currentInvalidatedSections,
                long currentInvalidationGeneration,
                PackedSectionMembership currentSuccessorGeneration,
                PackedSectionMembership currentSuccessorPresentation,
                PackedSectionMembership currentResolvedEmptySections,
                boolean currentSuccessorTopologyResolved,
                long currentSuccessorTopologyRevision,
                long currentSuccessorViewRevision
        ) {
            return candidateMembership == candidateViewState.visibleSectionMembership()
                    && candidateViewRevision == candidateViewState.revision()
                    && candidateAuthoritative == candidateViewState.authoritative()
                    && renderableSections == renderableSectionKeys
                    && renderableRevision == currentRenderableRevision
                    && sharedSections == sharedFrameState.sectionKeys()
                    && sharedRevisions == sharedFrameState.sectionContentRevisions()
                    && committedSections == currentCommittedSections
                    && committedViewRevision == currentCommittedViewRevision
                    && invalidatedSections == currentInvalidatedSections
                    && invalidationGeneration == currentInvalidationGeneration
                    && successorGeneration == currentSuccessorGeneration
                    && successorPresentation == currentSuccessorPresentation
                    && resolvedEmptySections == currentResolvedEmptySections
                    && successorTopologyResolved == currentSuccessorTopologyResolved
                    && successorTopologyRevision == currentSuccessorTopologyRevision
                    && successorViewRevision == currentSuccessorViewRevision;
        }
    }

    /** Immutable cross-generation evidence captured only for a rejected front. */
    public record CommittedFrontDiagnostic(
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

        public CommittedFrontDiagnostic {
            edge = Objects.requireNonNull(edge, "edge");
            committedSections = Set.copyOf(committedSections);
            requiredSections = Set.copyOf(requiredSections);
            missingSections = Set.copyOf(missingSections);
            renderableSections = Set.copyOf(renderableSections);
            committedRevisions = SectionRevisionSnapshot.copyOf(committedRevisions);
            sharedRevisions = SectionRevisionSnapshot.copyOf(sharedRevisions);
        }

        static CommittedFrontDiagnostic unavailable() {
            return UNAVAILABLE;
        }

        public boolean available() {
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
