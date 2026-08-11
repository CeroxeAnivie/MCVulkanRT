package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildCompletion;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildStatus;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompiler;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompilerSnapshot;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetSubmissionStatus;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetRetirementLookup;
import top.ceroxe.mcvulkanrt.integration.asset.RtAnimationTextureSink;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTransactionAssembler;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureResult;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureStatus;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFailureStage;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;
import top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticGate;
import top.ceroxe.mcvulkanrt.integration.environment.RtFrameEnvironmentSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtAssetResourceSource;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCapturePreflight;

import java.util.Objects;
import java.util.function.Supplier;

/** Bounded client-thread admission owner between G4 readiness, G5 capture and G7 workers. */
final class RtAssetCompilationPipeline implements AutoCloseable {
    private static final int MAX_ADMISSIONS_PER_TICK = 256;
    private static final int MAX_COMPLETIONS_PER_TICK = RtAssetCompiler.DEFAULT_TASK_CAPACITY;
    static final long MAX_ADMISSION_NANOS_PER_TICK = 1_000_000L;
    private static final int MAX_READY_HINTS_PER_POLL = 64;
    private static final int MAX_AUTHORITY_BLOCKED_SCANS_PER_TICK = 256;
    private static final int MAX_AUTHORITY_BLOCKED_WAKE_SCAN_SLOTS_PER_TICK = 1024;
    private static final int BLOCKED_RETIREMENT_SCANS_PER_TICK = 1 << 10;

    private final RtAuthorityRegistry registry;
    private final RtSnapshotFactory snapshots;
    private final RtAssetCompiler compiler;
    private final RtAssetResourceSource assetResources;
    private final RtDeferredSectionQueue deferredSections;
    private final RtAuthorityBlockedSectionLedger authorityBlockedSections;
    private final RtBlockedSectionLedger blockedSections;
    private final RtSceneTransactionAssembler scene;
    private final RtAnimationTextureSink animationTextureSink;
    private final RtSectionResidencyPolicy residency;
    private final Supplier<RtFrameEnvironmentSnapshot> frameEnvironment;
    private final long[] authorityWakeScratch = new long[MAX_AUTHORITY_BLOCKED_SCANS_PER_TICK];
    private final RtSectionCapturePreflight preflight = new RtSectionCapturePreflight();
    private final RtAssetAdmissionTrace admissionTrace =
            new RtAssetAdmissionTrace(RtAssetAdmissionTrace.DEFAULT_CAPACITY);
    private long captureAttempts;
    private long preflightAttempts;
    private long preflightCaptureRequired;
    private long preflightEmptySections;
    private long preflightEmptyLocalNoOps;
    private long preflightEmptyRemovalCaptures;
    private long preflightNotReady;
    private long preflightAwaitingAuthority;
    private long authorityBlockedDeferrals;
    private long preflightBlocked;
    private long preflightFailures;
    private final long[] preflightAdmissionCounts =
            new long[RtSectionCaptureAdmission.values().length];
    private long captured;
    private long captureNotReady;
    private long captureBackpressure;
    private long captureFailures;
    private long submitted;
    private long coalesced;
    private long submissionBackpressure;
    private long compilerCompletionBackpressure;
    private long completions;
    private long resultsClosed;
    private long tickSequence;
    private long observedLevelEpoch = -1L;
    private long observedAssetResourceGeneration = -1L;
    private long observedAcceptedSceneResets;
    private long deferredDiscardedOnClose;
    private long lastFailureSectionKey = RtReadySectionQueue.EMPTY;
    private long lastFailureDependencyFingerprint;
    private RtSnapshotCaptureStatus lastFailureStatus;
    private RtSnapshotFailureStage lastFailureStage = RtSnapshotFailureStage.NONE;
    private int maximumCaptureDeferrals;
    private int polledDeferrals;
    /**
     * A held replacement candidate already consumed a residency vacancy in
     * {@link RtSectionResidencyPolicy#pollHeldCandidate()}.  Keeping this bit next to the
     * poll result prevents the caller from accidentally charging the candidate through the
     * ordinary admission path a second time, which would immediately start another swap and
     * starve the camera region forever.
     */
    private boolean polledHeldCandidateAdmission;
    private boolean cameraPrioritySuppressedForTick;
    private int authorityBlockedScansThisTick;
    /**
     * G12 convergence barrier. Once the bounded camera core is complete, the first-cutover gate
     * must be able to observe result/retirement debt draining without the global ready queue
     * replenishing that debt on every client tick. This flag never skips completion or scene
     * maintenance; it only pauses new Section admissions until readiness either latches or the
     * camera core becomes incomplete again.
     */
    private boolean cutoverConvergenceRequested;
    private boolean closed;
    private boolean gateFailed;

    RtAssetCompilationPipeline(RtAuthorityRegistry registry, RtSnapshotFactory snapshots) {
        this(registry, snapshots, RtAssetResourceCatalog::current, null, null);
    }

    RtAssetCompilationPipeline(
            RtAuthorityRegistry registry,
            RtSnapshotFactory snapshots,
            RtSceneApplyGateway sceneGateway
    ) {
        this(registry, snapshots, RtAssetResourceCatalog::current, null, sceneGateway);
    }

    RtAssetCompilationPipeline(
            RtAuthorityRegistry registry,
            RtSnapshotFactory snapshots,
            RtAssetResourceSource assetResources
    ) {
        this(registry, snapshots, assetResources, null, null);
    }

    /** Test seam for deterministic worker-capacity fault injection; production supplies null. */
    RtAssetCompilationPipeline(
            RtAuthorityRegistry registry,
            RtSnapshotFactory snapshots,
            RtAssetResourceSource assetResources,
            RtAssetCompiler injectedCompiler
    ) {
        this(registry, snapshots, assetResources, injectedCompiler, null);
    }

    RtAssetCompilationPipeline(
            RtAuthorityRegistry registry,
            RtSnapshotFactory snapshots,
            RtAssetResourceSource assetResources,
            RtAssetCompiler injectedCompiler,
            RtSceneApplyGateway sceneGateway
    ) {
        this(
                registry, snapshots, assetResources, injectedCompiler, sceneGateway,
                RtSectionResidencyPolicy.disabled(registry), () -> null
        );
    }

    RtAssetCompilationPipeline(
            RtAuthorityRegistry registry,
            RtSnapshotFactory snapshots,
            RtAssetResourceSource assetResources,
            RtAssetCompiler injectedCompiler,
            RtSceneApplyGateway sceneGateway,
            RtSectionResidencyPolicy residency,
            Supplier<RtFrameEnvironmentSnapshot> frameEnvironment
    ) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
        this.assetResources = Objects.requireNonNull(assetResources, "assetResources");
        this.residency = Objects.requireNonNull(residency, "residency");
        this.frameEnvironment = Objects.requireNonNull(frameEnvironment, "frameEnvironment");
        compiler = injectedCompiler == null
                ? new RtAssetCompiler(this::isCurrent)
                : injectedCompiler;
        deferredSections = new RtDeferredSectionQueue(registry.readySectionCapacity());
        authorityBlockedSections = new RtAuthorityBlockedSectionLedger(registry.readySectionCapacity());
        blockedSections = new RtBlockedSectionLedger(registry.readySectionCapacity());
        scene = sceneGateway == null ? null
                : new RtSceneTransactionAssembler(sceneGateway, this::isCurrent);
        animationTextureSink = scene == null ? null : scene::offerAnimatedTexture;
        if (scene != null) {
            registry.installSectionRetirementGate(this::releaseSectionRetirement);
            scene.installSectionResidencyObserver(residency);
            residency.installRetirementRelease(this::releaseSectionResidency);
            residency.installEvictionSafety(this::safeToEvictSection);
        }
    }

    void tick() {
        tick(MAX_ADMISSION_NANOS_PER_TICK);
    }

    void tick(long admissionNanos) {
        if (closed) return;
        if (admissionNanos <= 0L) {
            throw new IllegalArgumentException("asset admission budget must be positive");
        }
        if (tickSequence == Long.MAX_VALUE) {
            gateFailed = true;
            return;
        }
        tickSequence++;
        cameraPrioritySuppressedForTick = false;
        authorityBlockedScansThisTick = 0;
        synchronizeSceneEpochs();
        residency.observeCamera(frameEnvironment.get());
        blockedSections.retireInvalidGenerations(registry, BLOCKED_RETIREMENT_SCANS_PER_TICK);
        drainCompletions(MAX_COMPLETIONS_PER_TICK);
        residency.maintain();
        if (cutoverConvergenceRequested
                && !residency.snapshot().cameraRegionReady()) {
            // A camera move invalidates the previous convergence window. Resume normal
            // camera-priority admission so the new bounded core can become complete again.
            cutoverConvergenceRequested = false;
        }
        if (!cutoverConvergenceRequested) {
            long started = System.nanoTime();
            admissions:
            for (int admitted = 0; admitted < MAX_ADMISSIONS_PER_TICK; admitted++) {
                if (System.nanoTime() - started >= admissionNanos) break;
                long sectionKey = pollNextSection(((tickSequence + admitted) & 1L) == 0L);
                if (sectionKey == RtReadySectionQueue.EMPTY) break;
                // Preserve the ordered G4 barrier only for this Section. Other ready Sections may
                // proceed while its owner-local event is still queued; stale completion checks
                // remain the final publication guard.
                if (registry.sectionPresent(sectionKey)
                        && registry.snapshotAdmissionBlocked(sectionKey)) {
                    if (authorityBlockedSections.contains(sectionKey)) {
                        // Poll/preflight can observe the same unchanged barrier through two
                        // bounded paths in one tick. Keep the key event-woken instead of charging
                        // another deferral or performing wake/reblock amplification.
                        authorityBlockedSections.suppress(sectionKey);
                    } else {
                        authorityBlockedDeferrals++;
                        if (!authorityBlockedSections.block(sectionKey)) gateFailed = true;
                    }
                    // The ready queue remains the sole owner of this hint. The authority ledger is
                    // only a duplicate-suppression index; moving the key into a second debt queue
                    // would strand it when G3/G4 clears without emitting another ready event.
                    if (!registry.requeueReadySection(sectionKey)) gateFailed = true;
                    // Keep the exact hint, but do not select the same blocked camera candidate on
                    // every remaining admission slot in this tick. The event-woken ledger keeps
                    // the owner-local debt out of the generic capture delay heap.
                    cameraPrioritySuppressedForTick = true;
                    continue;
                }
                RtSectionResidencyPolicy.Admission residencyAdmission = resolveResidencyAdmission(
                        residency, sectionKey, polledHeldCandidateAdmission
                );
                polledHeldCandidateAdmission = false;
                if (residencyAdmission != RtSectionResidencyPolicy.Admission.ADMIT) {
                    if (residencyAdmission == RtSectionResidencyPolicy.Admission.DEFER
                            && !registry.requeueReadySection(sectionKey)) gateFailed = true;
                    continue;
                }
                int priorDeferrals = polledDeferrals;
                preflightAttempts++;
                snapshots.preflightSection(sectionKey, preflight);
                RtSectionCaptureAdmission admission = preflight.admission();
                preflightAdmissionCounts[admission.ordinal()]++;
                if (admission == RtSectionCaptureAdmission.EMPTY_SECTION) {
                    preflightEmptySections++;
                    if (!compiler.hasPublishedIdentity(
                            sectionKey, preflight.levelEpoch(), preflight.recordGeneration())) {
                        preflightEmptyLocalNoOps++;
                        admissionTrace.record(
                                sectionKey, admission, null, RtSnapshotFailureStage.NONE,
                                0L, priorDeferrals, registry.readySectionDebt(),
                                deferredSections.size()
                        );
                        continue;
                    }
                    // A prior non-empty generation owns real IDs. Preserve the normal immutable
                    // capture path so the compiler emits an EMPTY result carrying exact removals.
                    preflightEmptyRemovalCaptures++;
                    admission = RtSectionCaptureAdmission.CAPTURE_REQUIRED;
                }
                if (admission != RtSectionCaptureAdmission.CAPTURE_REQUIRED) {
                    handlePreflightRefusal(sectionKey, preflight, priorDeferrals);
                    continue;
                }
                preflightCaptureRequired++;
                captureAttempts++;
                RtSnapshotCaptureResult<RtSectionSnapshot> capture = snapshots.captureSection(sectionKey);
                admissionTrace.record(
                        sectionKey, admission, capture.status(), capture.failureStage(),
                        capture.dependencyFingerprint(), priorDeferrals,
                        registry.readySectionDebt(), deferredSections.size()
                );
                if (capture.status() != RtSnapshotCaptureStatus.CAPTURED) {
                    handleCaptureRefusal(sectionKey, capture, priorDeferrals);
                    continue;
                }
                captured++;
                RtSectionSnapshot snapshot = capture.snapshot();
                RtAssetSubmissionStatus submission = compiler.submit(snapshot);
                switch (submission) {
                    case ACCEPTED -> submitted++;
                    case COALESCED -> coalesced++;
                    case BACKPRESSURE -> {
                        submissionBackpressure++;
                        snapshot.close();
                        defer(sectionKey, priorDeferrals);
                        // Stop producing more G7 work this tick, but never skip the downstream G8
                        // maintenance that releases result leases and breaks the pressure cycle.
                        break admissions;
                    }
                    case INVALID_INPUT, CLOSED -> {
                        snapshot.close();
                        captureFailures++;
                        gateFailed = true;
                        rememberFailure(
                                sectionKey, RtSnapshotCaptureStatus.INVALID_SOURCE,
                                RtSnapshotFailureStage.POST_VALIDATION,
                                capture.dependencyFingerprint()
                        );
                    }
                }
            }
        }
        drainCompletions(MAX_COMPLETIONS_PER_TICK);
        if (scene != null) {
            RtAssetResourceCatalog.drainAnimationUpdates(animationTextureSink, 256);
            scene.tick(blockedSections.size() != 0);
            residency.maintain();
            retireOldWorldIdentitiesAfterAcceptedReset();
        }
        if (compiler.gateFailed()) gateFailed = true;
    }

    /**
     * Requests or releases the G12 first-cutover convergence barrier. The caller must be the
     * client/render owner that already owns the immutable pipeline snapshot.
     */
    void requestCutoverConvergence(boolean requested) {
        if (closed || gateFailed) return;
        cutoverConvergenceRequested = requested;
    }

    RtAssetCompilationPipelineSnapshot snapshot() {
        RtAssetCompilerSnapshot compilerSnapshot = compiler.snapshot();
        RtSceneGateSnapshot sceneSnapshot = scene == null ? null : scene.snapshot();
        RtSectionResidencySnapshot residencySnapshot = residency.snapshot();
        return new RtAssetCompilationPipelineSnapshot(
                preflightAttempts, preflightCaptureRequired,
                preflightEmptySections, preflightEmptyLocalNoOps,
                preflightEmptyRemovalCaptures, preflightNotReady,
                preflightAwaitingAuthority,
                authorityBlockedDeferrals,
                authorityBlockedSections.size(), authorityBlockedSections.offers(),
                authorityBlockedSections.coalesced(), authorityBlockedSections.wakeups(),
                authorityBlockedSections.suppressedWakeups(),
                authorityBlockedSections.backpressure(),
                authorityBlockedSections.boundedPrimitivePayloadBytes(),
                preflightBlocked, preflightFailures,
                preflightAdmissionCounts[RtSectionCaptureAdmission.BLOCKED_RESOURCE_GENERATION.ordinal()],
                preflightAdmissionCounts[RtSectionCaptureAdmission.BLOCKED_FLUID_ASSETS.ordinal()],
                preflightAdmissionCounts[RtSectionCaptureAdmission.BLOCKED_AMBIENT_OCCLUSION.ordinal()],
                preflightAdmissionCounts[RtSectionCaptureAdmission.BLOCKED_ANIMATION_CLOCK.ordinal()],
                preflightAdmissionCounts[RtSectionCaptureAdmission.BLOCKED_ORIGIN_PRECISION.ordinal()],
                captureAttempts, captured, captureNotReady, captureBackpressure,
                captureFailures, submitted, coalesced, submissionBackpressure,
                compilerCompletionBackpressure, completions,
                resultsClosed + (sceneSnapshot == null ? 0L : sceneSnapshot.resultsReleased()),
                registry.readySectionDebt(),
                registry.maximumReadySectionDebt(), registry.readySectionBackpressure(),
                deferredSections.size(), deferredSections.maximumSize(),
                deferredSections.offers(), deferredSections.coalesced(),
                deferredSections.polled(), deferredSections.cancelled(),
                deferredSections.backpressure(), deferredSections.boundedPrimitivePayloadBytes(),
                maximumCaptureDeferrals,
                0, 0, 0L, 0L, 0L, 0L, 0L,
                blockedSections.size(), blockedSections.maximumSize(), blockedSections.offers(),
                blockedSections.coalesced(), blockedSections.wakeups(),
                blockedSections.suppressedWakeups(), blockedSections.retiredGenerations(),
                blockedSections.retirementScans(), blockedSections.backpressure(),
                blockedSections.boundedPrimitivePayloadBytes(),
                deferredDiscardedOnClose, lastFailureSectionKey, lastFailureStatus,
                lastFailureStage, lastFailureDependencyFingerprint,
                admissionTrace.capacity(), admissionTrace.boundedPayloadBytes(),
                admissionTrace.nextSequence(), admissionTrace.overwritten(),
                closed, gateFailed || compilerSnapshot.gateFailed() || residencySnapshot.gateFailed()
                        || sceneSnapshot != null && sceneSnapshot.gateFailed(),
                residencySnapshot, compilerSnapshot, sceneSnapshot
        );
    }

    RtSectionResidencySnapshot residencySnapshot() {
        return residency.snapshot();
    }

    long acceptedSceneRevision() {
        return scene == null ? -1L : scene.acceptedSceneRevision();
    }

    long acceptedDynamicEnvironmentRevision() {
        return scene == null ? 0L : scene.acceptedDynamicEnvironmentRevision();
    }

    long acceptedDynamicEnvironmentLevelEpoch() {
        return scene == null ? 0L : scene.acceptedDynamicEnvironmentLevelEpoch();
    }

    long acceptedSceneResetCount() {
        return scene == null ? 0L : scene.acceptedResetCount();
    }

    RtSceneTransactionAssembler sceneAssembler() { return scene; }

    boolean frameSemanticBlocked() {
        // A scene-local blocked ledger is only the dynamic half of replacement readiness. G6 may
        // already prove that an entire semantic domain lacks a correctness input before the first
        // affected Section is discovered. Publishing during that window produced a real black/
        // vanilla flicker in G10, so both sources now participate in the same fail-closed gate.
        return RtSemanticGate.production().blockedCount() != 0 || blockedSections.size() != 0
                || scene != null && scene.dynamicSemanticBlocked();
    }

    boolean frameGateFailed() {
        return gateFailed || residency.gateFailed() || scene != null && scene.gateFailed();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        deferredDiscardedOnClose += deferredSections.size();
        deferredSections.clear();
        authorityBlockedSections.clear();
        blockedSections.clear();
        drainCompletions(Integer.MAX_VALUE);
        // G8 owns every result already removed from the compiler completion queue. Return those
        // leases before G7 performs its terminal zero-debt audit; reversing this order reports a
        // false compiler failure whenever shutdown catches a scene transaction in flight.
        if (scene != null) scene.close();
        residency.close();
        compiler.close();
        drainCompletions(Integer.MAX_VALUE);
        RtAssetCompilerSnapshot finalCompiler = compiler.snapshot();
        if (finalCompiler.activeResultLeases() != 0
                || finalCompiler.reservedResultBytes() != 0L
                || finalCompiler.pending() != 0
                || finalCompiler.building() != 0
                || finalCompiler.completed() != 0) {
            gateFailed = true;
        }
    }

    /**
     * Restricted JVM shutdown cleanup. The hook cannot become the G7 completion owner, so it
     * stops the compiler through its non-publishing shutdown path and leaves any unproven debt in
     * the final snapshot instead of crossing the runtime owner boundary.
     */
    void closeFromShutdownHook() {
        if (closed) return;
        closed = true;
        deferredDiscardedOnClose += deferredSections.size();
        deferredSections.clear();
        authorityBlockedSections.clear();
        blockedSections.clear();
        if (scene != null) scene.close();
        residency.close();
        compiler.closeFromShutdownHook();
        RtAssetCompilerSnapshot finalCompiler = compiler.snapshot();
        if (finalCompiler.activeResultLeases() != 0
                || finalCompiler.reservedResultBytes() != 0L
                || finalCompiler.pending() != 0
                || finalCompiler.building() != 0
                || finalCompiler.completed() != 0) {
            gateFailed = true;
        }
    }

    private boolean isCurrent(RtSnapshotTaskStamp stamp) {
        return registry.matchesAssetBuild(
                stamp.key(), stamp.levelEpoch(), stamp.recordGeneration(),
                stamp.ownerGeneration(), stamp.lastMutationSequence(), stamp.dependencyStamp()
        )
                && assetResources.current() == stamp.resources().assetResources();
    }

    RtAssetAdmissionTraceEntry admissionTraceEntry(long sequence) {
        return admissionTrace.entry(sequence);
    }

    void requestSceneReset() {
        if (scene == null || closed) return;
        scene.requestReset(assetResources.current().generation());
    }

    private void retireOldWorldIdentitiesAfterAcceptedReset() {
        long acceptedResets = scene.acceptedResetCount();
        if (acceptedResets == observedAcceptedSceneResets) return;
        observedAcceptedSceneResets = acceptedResets;
        compiler.retireOtherLevelEpochs(registry.levelEpoch());
    }

    private void synchronizeSceneEpochs() {
        if (scene == null) return;
        long levelEpoch = registry.levelEpoch();
        long resourceGeneration = assetResources.current().generation();
        if (observedLevelEpoch == levelEpoch
                && observedAssetResourceGeneration == resourceGeneration) return;
        observedLevelEpoch = levelEpoch;
        observedAssetResourceGeneration = resourceGeneration;
        scene.requestReset(resourceGeneration);
    }

    boolean releaseSectionRetirement(
            long sectionKey,
            long levelEpoch,
            long retiredGeneration
    ) {
        RtAssetRetirementLookup lookup = compiler.retirement(
                sectionKey, levelEpoch, retiredGeneration
        );
        if (lookup.status() == RtAssetRetirementLookup.Status.ABSENT) return true;
        if (lookup.status() == RtAssetRetirementLookup.Status.BUSY || scene == null) {
            return scene == null && lookup.status() == RtAssetRetirementLookup.Status.READY
                    && compiler.retire(sectionKey, levelEpoch, retiredGeneration);
        }
        if (scene.retirementAccepted(sectionKey, levelEpoch, retiredGeneration)) {
            if (!compiler.retire(sectionKey, levelEpoch, retiredGeneration)
                    || !scene.consumeAcceptedRetirement(
                    sectionKey, levelEpoch, retiredGeneration)) {
                gateFailed = true;
                return false;
            }
            return true;
        }
        if (!scene.offerRetirement(
                sectionKey, levelEpoch, retiredGeneration, lookup.ids())) {
            gateFailed = true;
        }
        return false;
    }

    private boolean releaseSectionResidency(
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        return releaseSectionRetirement(sectionKey, levelEpoch, recordGeneration);
    }

    private boolean safeToEvictSection(
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        return !compiler.hasWorkFor(sectionKey, levelEpoch, recordGeneration)
                && (scene == null || !scene.hasOpenResultFor(
                sectionKey, levelEpoch, recordGeneration));
    }

    private void handleCaptureRefusal(
            long sectionKey,
            RtSnapshotCaptureResult<RtSectionSnapshot> capture,
            int priorDeferrals
    ) {
        switch (capture.status()) {
            case NOT_READY, STALE -> {
                captureNotReady++;
                defer(sectionKey, priorDeferrals);
            }
            case BACKPRESSURE -> {
                captureBackpressure++;
                defer(sectionKey, priorDeferrals);
            }
            case INVALID_SOURCE, SOURCE_FAILURE, WRONG_THREAD, CLOSED -> {
                captureFailures++;
                gateFailed = true;
                rememberFailure(
                        sectionKey, capture.status(), capture.failureStage(),
                        capture.dependencyFingerprint()
                );
            }
            case CAPTURED -> throw new AssertionError("captured snapshot entered refusal path");
        }
    }

    private void handlePreflightRefusal(
            long sectionKey,
            RtSectionCapturePreflight preflight,
            int priorDeferrals
    ) {
        RtSectionCaptureAdmission admission = preflight.admission();
        if (admission == RtSectionCaptureAdmission.AWAITING_AUTHORITY_DRAIN) {
            preflightAwaitingAuthority++;
            // A same-thread state change between poll and preflight is not expected, but keeping
            // the key in the registry's original coalescing owner is still lossless and bounded.
            authorityBlockedDeferrals++;
            defer(sectionKey, priorDeferrals);
            admissionTrace.record(
                    sectionKey, admission, null, RtSnapshotFailureStage.AUTHORITY,
                    0L, priorDeferrals, registry.readySectionDebt(),
                    deferredSections.size()
            );
            return;
        }
        if (admission.blocked()) {
            preflightBlocked++;
            if (!blockedSections.block(preflight)) gateFailed = true;
            admissionTrace.record(
                    sectionKey, admission, null, RtSnapshotFailureStage.NONE,
                    0L, priorDeferrals, registry.readySectionDebt(), blockedSections.size()
            );
            return;
        }
        if (admission.retryable()) {
            preflightNotReady++;
            admissionTrace.record(
                    sectionKey, admission, null, RtSnapshotFailureStage.AUTHORITY,
                    0L, priorDeferrals, registry.readySectionDebt(), deferredSections.size()
            );
            return;
        }
        preflightFailures++;
        gateFailed = true;
        admissionTrace.record(
                sectionKey, admission, null, RtSnapshotFailureStage.AUTHORITY,
                0L, priorDeferrals, registry.readySectionDebt(), deferredSections.size()
        );
        rememberFailure(
                sectionKey,
                admission == RtSectionCaptureAdmission.SOURCE_FAILURE
                        ? RtSnapshotCaptureStatus.SOURCE_FAILURE
                        : RtSnapshotCaptureStatus.INVALID_SOURCE,
                RtSnapshotFailureStage.AUTHORITY,
                0L
        );
    }

    private long pollNextSection(boolean deferredFirst) {
        polledHeldCandidateAdmission = false;
        // The registry ready queue is already bounded and coalesces by Section key. Consuming it
        // while ordered G3/G4 work is outstanding only moves the same owner into a second queue
        // after an avoidable live preflight. Leave every hint in its original queue until the
        // exact-vector capture predicate can possibly succeed.
        // G3/G4 debt is global bookkeeping, but a ready Section carries its own exact authority
        // vector. Do not starve the bounded ready queue while unrelated Sections are still being
        // reconciled; preflight/capture validation will reject a Section whose own vector moved.
        long cameraCandidate = cameraPrioritySuppressedForTick
                ? RtReadySectionQueue.EMPTY : residency.nextCameraRegionCandidate();
        if (cameraCandidate != RtReadySectionQueue.EMPTY
                && (deferredSections.contains(cameraCandidate)
                || authorityBlockedSections.contains(cameraCandidate))) {
            cameraCandidate = RtReadySectionQueue.EMPTY;
        }
        if (cameraCandidate != RtReadySectionQueue.EMPTY) {
            long preferred = registry.pollPreferredReadySection(cameraCandidate);
            polledDeferrals = deferredSections.cancel(cameraCandidate);
            // A ready authority record is sufficient to enter the normal immutable capture path
            // even when its coalesced ready hint was lost to bounded-queue backpressure.
            long selected = preferred != RtReadySectionQueue.EMPTY ? preferred : cameraCandidate;
            return wakeAuthorityBlockedHint(selected);
        }
        long held = residency.pollHeldCandidate();
        if (held != RtReadySectionQueue.EMPTY) {
            polledHeldCandidateAdmission = true;
            polledDeferrals = deferredSections.cancel(held);
            return wakeAuthorityBlockedHint(held);
        }
        long sectionKey;
        if (deferredFirst) {
            sectionKey = deferredSections.pollDue(tickSequence);
            if (sectionKey != RtDeferredSectionQueue.EMPTY) {
                polledDeferrals = deferredSections.lastPolledDeferrals();
                return wakeAuthorityBlockedHint(sectionKey);
            }
        }
        for (int scanned = 0; scanned < MAX_READY_HINTS_PER_POLL; scanned++) {
            sectionKey = registry.pollReadySectionSkippingAuthorityBlocked(MAX_READY_HINTS_PER_POLL);
            if (sectionKey == RtReadySectionQueue.EMPTY) break;
            polledDeferrals = deferredSections.cancel(sectionKey);
            if (blockedSections.suppressUnchangedReady(sectionKey, registry)) continue;
            long selected = wakeAuthorityBlockedHint(sectionKey);
            if (selected != RtReadySectionQueue.EMPTY) return selected;
            if (authorityBlockedScansThisTick >= MAX_AUTHORITY_BLOCKED_SCANS_PER_TICK) {
                return RtReadySectionQueue.EMPTY;
            }
        }
        if (!deferredFirst) {
            sectionKey = deferredSections.pollDue(tickSequence);
            if (sectionKey != RtDeferredSectionQueue.EMPTY) {
                polledDeferrals = deferredSections.lastPolledDeferrals();
                return wakeAuthorityBlockedHint(sectionKey);
            }
        }
        polledDeferrals = 0;
        return RtReadySectionQueue.EMPTY;
    }

    /**
     * Preserves the single-admission contract between the replacement handoff owner and the
     * normal ready-Section path.  A held candidate has already consumed the exact vacancy created
     * by its paired retirement; sending it through {@code policy.admission()} again would reserve
     * a second victim instead of compiling the candidate.
     */
    static RtSectionResidencyPolicy.Admission resolveResidencyAdmission(
            RtSectionResidencyPolicy policy,
            long sectionKey,
            boolean heldCandidateAlreadyAdmitted
    ) {
        return heldCandidateAlreadyAdmitted
                ? RtSectionResidencyPolicy.Admission.ADMIT
                : policy.admission(sectionKey);
    }

    /**
     * Consumes a ready hint without turning an unchanged authority barrier into retry work. A key
     * already held by the ledger stays there until the owner predicate changes; a fresh hint after
     * that change removes it exactly once.
     */
    private long wakeAuthorityBlockedHint(long sectionKey) {
        if (sectionKey == RtReadySectionQueue.EMPTY) return RtReadySectionQueue.EMPTY;
        boolean stillBlocked = registry.sectionPresent(sectionKey)
                && registry.snapshotAdmissionBlocked(sectionKey);
        if (!stillBlocked) {
            authorityBlockedSections.wake(sectionKey);
            return sectionKey;
        }
        if (authorityBlockedSections.contains(sectionKey)) {
            authorityBlockedSections.suppress(sectionKey);
        } else {
            authorityBlockedDeferrals++;
            authorityBlockedScansThisTick++;
            if (!authorityBlockedSections.block(sectionKey)) gateFailed = true;
        }
        if (!registry.requeueReadySection(sectionKey)) gateFailed = true;
        cameraPrioritySuppressedForTick = true;
        return RtReadySectionQueue.EMPTY;
    }

    private void defer(long sectionKey, int priorDeferrals) {
        int nextDeferrals = Math.min(30, priorDeferrals + 1);
        if (nextDeferrals > maximumCaptureDeferrals) maximumCaptureDeferrals = nextDeferrals;
        if (!deferredSections.defer(sectionKey, tickSequence, priorDeferrals)) gateFailed = true;
    }

    private void rememberFailure(
            long sectionKey,
            RtSnapshotCaptureStatus status,
            RtSnapshotFailureStage stage,
            long dependencyFingerprint
    ) {
        lastFailureSectionKey = sectionKey;
        lastFailureStatus = status;
        lastFailureStage = stage;
        lastFailureDependencyFingerprint = dependencyFingerprint;
    }

    private void drainCompletions(int limit) {
        for (int index = 0; index < limit; index++) {
            if (scene != null && !closed && !scene.canAcceptResult()) return;
            RtAssetBuildCompletion completion = compiler.pollCompletion();
            if (completion == null) return;
            completions++;
            if (completion.status() == RtAssetBuildStatus.BACKPRESSURE) {
                compilerCompletionBackpressure++;
                // The snapshot lease has already been released by the worker. Preserve only the
                // stable Section key and let the normal G4/G5 preflight rebuild current inputs.
                if (!closed) defer(completion.stamp().key(), 0);
            }
            if (completion.result() != null) {
                if (residency.discardsResultForPendingEviction(completion.result())) {
                    completion.result().close();
                    resultsClosed++;
                    continue;
                }
                if (scene == null || closed) {
                    completion.result().close();
                    resultsClosed++;
                } else if (!scene.offer(completion.result())) {
                    completion.result().close();
                    resultsClosed++;
                    gateFailed = true;
                }
            }
        }
    }
}
