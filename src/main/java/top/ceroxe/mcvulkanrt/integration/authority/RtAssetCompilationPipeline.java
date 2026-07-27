package top.ceroxe.mcvulkanrt.integration.authority;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildCompletion;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildStatus;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompiler;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompilerSnapshot;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetSubmissionStatus;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureResult;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureStatus;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFailureStage;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtAssetResourceSource;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCapturePreflight;

import java.util.Objects;

/** Bounded client-thread admission owner between G4 readiness, G5 capture and G7 workers. */
final class RtAssetCompilationPipeline implements AutoCloseable {
    private static final int MAX_ADMISSIONS_PER_TICK = 256;
    private static final int MAX_COMPLETIONS_PER_TICK = RtAssetCompiler.DEFAULT_TASK_CAPACITY;
    private static final long MAX_ADMISSION_NANOS_PER_TICK = 1_000_000L;
    private static final int MAX_READY_HINTS_PER_POLL = 64;
    private static final int BLOCKED_RETIREMENT_SCANS_PER_TICK = 1 << 10;

    private final RtAuthorityRegistry registry;
    private final RtSnapshotFactory snapshots;
    private final RtAssetCompiler compiler;
    private final RtAssetResourceSource assetResources;
    private final RtDeferredSectionQueue deferredSections;
    private final RtAwaitingAuthoritySectionQueue awaitingAuthoritySections;
    private final RtBlockedSectionLedger blockedSections;
    private final RtSectionCapturePreflight preflight = new RtSectionCapturePreflight();
    private final RtAssetAdmissionTrace admissionTrace =
            new RtAssetAdmissionTrace(RtAssetAdmissionTrace.DEFAULT_CAPACITY);
    private long captureAttempts;
    private long preflightAttempts;
    private long preflightCaptureRequired;
    private long preflightNotReady;
    private long preflightAwaitingAuthority;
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
    private long deferredDiscardedOnClose;
    private long lastFailureSectionKey = RtReadySectionQueue.EMPTY;
    private long lastFailureDependencyFingerprint;
    private RtSnapshotCaptureStatus lastFailureStatus;
    private RtSnapshotFailureStage lastFailureStage = RtSnapshotFailureStage.NONE;
    private int maximumCaptureDeferrals;
    private int polledDeferrals;
    private boolean closed;
    private boolean gateFailed;

    RtAssetCompilationPipeline(RtAuthorityRegistry registry, RtSnapshotFactory snapshots) {
        this(registry, snapshots, RtAssetResourceCatalog::current);
    }

    RtAssetCompilationPipeline(
            RtAuthorityRegistry registry,
            RtSnapshotFactory snapshots,
            RtAssetResourceSource assetResources
    ) {
        this(registry, snapshots, assetResources, null);
    }

    /** Test seam for deterministic worker-capacity fault injection; production supplies null. */
    RtAssetCompilationPipeline(
            RtAuthorityRegistry registry,
            RtSnapshotFactory snapshots,
            RtAssetResourceSource assetResources,
            RtAssetCompiler injectedCompiler
    ) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
        this.assetResources = Objects.requireNonNull(assetResources, "assetResources");
        compiler = injectedCompiler == null
                ? new RtAssetCompiler(this::isCurrent)
                : injectedCompiler;
        deferredSections = new RtDeferredSectionQueue(registry.readySectionCapacity());
        awaitingAuthoritySections = new RtAwaitingAuthoritySectionQueue(registry.readySectionCapacity());
        blockedSections = new RtBlockedSectionLedger(registry.readySectionCapacity());
    }

    void tick() {
        if (closed) return;
        if (tickSequence == Long.MAX_VALUE) {
            gateFailed = true;
            return;
        }
        tickSequence++;
        blockedSections.retireInvalidGenerations(registry, BLOCKED_RETIREMENT_SCANS_PER_TICK);
        drainCompletions(MAX_COMPLETIONS_PER_TICK);
        long started = System.nanoTime();
        for (int admitted = 0; admitted < MAX_ADMISSIONS_PER_TICK; admitted++) {
            if (System.nanoTime() - started >= MAX_ADMISSION_NANOS_PER_TICK) break;
            long sectionKey = pollNextSection(((tickSequence + admitted) & 1L) == 0L);
            if (sectionKey == RtReadySectionQueue.EMPTY) break;
            int priorDeferrals = polledDeferrals;
            preflightAttempts++;
            snapshots.preflightSection(sectionKey, preflight);
            RtSectionCaptureAdmission admission = preflight.admission();
            preflightAdmissionCounts[admission.ordinal()]++;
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
                    return;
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
        drainCompletions(MAX_COMPLETIONS_PER_TICK);
    }

    RtAssetCompilationPipelineSnapshot snapshot() {
        RtAssetCompilerSnapshot compilerSnapshot = compiler.snapshot();
        return new RtAssetCompilationPipelineSnapshot(
                preflightAttempts, preflightCaptureRequired, preflightNotReady,
                preflightAwaitingAuthority,
                preflightBlocked, preflightFailures,
                preflightAdmissionCounts[RtSectionCaptureAdmission.BLOCKED_RESOURCE_GENERATION.ordinal()],
                preflightAdmissionCounts[RtSectionCaptureAdmission.BLOCKED_FLUID_ASSETS.ordinal()],
                preflightAdmissionCounts[RtSectionCaptureAdmission.BLOCKED_AMBIENT_OCCLUSION.ordinal()],
                preflightAdmissionCounts[RtSectionCaptureAdmission.BLOCKED_ANIMATION_CLOCK.ordinal()],
                preflightAdmissionCounts[RtSectionCaptureAdmission.BLOCKED_ORIGIN_PRECISION.ordinal()],
                captureAttempts, captured, captureNotReady, captureBackpressure,
                captureFailures, submitted, coalesced, submissionBackpressure,
                compilerCompletionBackpressure, completions, resultsClosed,
                registry.readySectionDebt(),
                registry.maximumReadySectionDebt(), registry.readySectionBackpressure(),
                deferredSections.size(), deferredSections.maximumSize(),
                deferredSections.offers(), deferredSections.coalesced(),
                deferredSections.polled(), deferredSections.cancelled(),
                deferredSections.backpressure(), deferredSections.boundedPrimitivePayloadBytes(),
                maximumCaptureDeferrals,
                awaitingAuthoritySections.size(), awaitingAuthoritySections.maximumSize(),
                awaitingAuthoritySections.offers(), awaitingAuthoritySections.coalesced(),
                awaitingAuthoritySections.polled(), awaitingAuthoritySections.backpressure(),
                awaitingAuthoritySections.boundedPrimitivePayloadBytes(),
                blockedSections.size(), blockedSections.maximumSize(), blockedSections.offers(),
                blockedSections.coalesced(), blockedSections.wakeups(),
                blockedSections.suppressedWakeups(), blockedSections.retiredGenerations(),
                blockedSections.retirementScans(), blockedSections.backpressure(),
                blockedSections.boundedPrimitivePayloadBytes(),
                deferredDiscardedOnClose, lastFailureSectionKey, lastFailureStatus,
                lastFailureStage, lastFailureDependencyFingerprint,
                admissionTrace.capacity(), admissionTrace.boundedPayloadBytes(),
                admissionTrace.nextSequence(), admissionTrace.overwritten(),
                closed, gateFailed || compilerSnapshot.gateFailed(), compilerSnapshot
        );
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        deferredDiscardedOnClose += deferredSections.size();
        deferredSections.clear();
        awaitingAuthoritySections.clear();
        blockedSections.clear();
        drainCompletions(Integer.MAX_VALUE);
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
            if (!awaitingAuthoritySections.offer(sectionKey)) gateFailed = true;
            admissionTrace.record(
                    sectionKey, admission, null, RtSnapshotFailureStage.AUTHORITY,
                    0L, priorDeferrals, registry.readySectionDebt(),
                    awaitingAuthoritySections.size()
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
        long sectionKey;
        if (deferredFirst) {
            sectionKey = deferredSections.pollDue(tickSequence);
            if (sectionKey != RtDeferredSectionQueue.EMPTY) {
                polledDeferrals = deferredSections.lastPolledDeferrals();
                return sectionKey;
            }
        }
        if (!registry.snapshotAdmissionBlocked()) {
            sectionKey = awaitingAuthoritySections.poll();
            if (sectionKey != RtReadySectionQueue.EMPTY) {
                polledDeferrals = deferredSections.cancel(sectionKey);
                return sectionKey;
            }
        }
        for (int scanned = 0; scanned < MAX_READY_HINTS_PER_POLL; scanned++) {
            sectionKey = registry.pollReadySection();
            if (sectionKey == RtReadySectionQueue.EMPTY) break;
            polledDeferrals = deferredSections.cancel(sectionKey);
            if (blockedSections.suppressUnchangedReady(sectionKey, registry)) continue;
            return sectionKey;
        }
        if (!deferredFirst) {
            sectionKey = deferredSections.pollDue(tickSequence);
            if (sectionKey != RtDeferredSectionQueue.EMPTY) {
                polledDeferrals = deferredSections.lastPolledDeferrals();
                return sectionKey;
            }
        }
        polledDeferrals = 0;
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
                completion.result().close();
                resultsClosed++;
            }
        }
    }
}
