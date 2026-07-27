package top.ceroxe.mcvulkanrt.integration.scene;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetIds;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleSnapshot;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleState;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;

import java.util.Objects;
import java.util.function.Predicate;

/** Client-thread G8 owner for bounded batching, exact apply acceptance and lease release. */
public final class RtSceneTransactionAssembler implements AutoCloseable {
    public static final int DEFAULT_PENDING_RESULT_CAPACITY = 1 << 10;
    public static final int DEFAULT_RETIREMENT_CAPACITY = 1 << 12;
    public static final int DEFAULT_MAX_RESULTS_PER_TRANSACTION = 256;
    private static final int IDLE_LIFECYCLE_SAMPLE_INTERVAL_TICKS = 32;
    private static final long INITIAL_PROVIDER_RETRY_BACKOFF_NANOS = 1_000_000L;
    private static final long MAXIMUM_PROVIDER_RETRY_BACKOFF_NANOS = 50_000_000L;

    private final RtSceneApplyGateway gateway;
    private final Predicate<RtSnapshotTaskStamp> validity;
    private final RtSceneResultQueue pendingResults;
    private final RtSceneRetirementLedger retirements;
    private final RtSceneTransactionFactory transactionFactory = new RtSceneTransactionFactory();
    private final RtSceneLatencyHistogram assemblyLatency = new RtSceneLatencyHistogram();
    private final RtSceneLatencyHistogram applyQueueLatency = new RtSceneLatencyHistogram();
    private final RtSceneLatencyHistogram applyLatency = new RtSceneLatencyHistogram();
    private final RtSceneLatencyHistogram applyObservationLatency = new RtSceneLatencyHistogram();
    private final RtSceneLatencyHistogram applyWallLatency = new RtSceneLatencyHistogram();
    private final int maximumResultsPerTransaction;

    private RtSceneTransactionBatch prepared;
    private RtSceneTransactionBatch inFlight;
    private long acceptedSceneRevision = -1L;
    private long nextSceneRevision;
    private long acceptedResourceGeneration;
    private long resetSequence;
    private boolean resetPending;
    private boolean semanticBlocked;
    private boolean revisionExhausted;
    private boolean closed;
    private boolean gateFailed;

    private long transactionsBuilt;
    private long transactionsAdmitted;
    private long transactionsAccepted;
    private long admissionBackpressure;
    private long retryDeferredTicks;
    private long retryNotBeforeNanos;
    private long currentRetryBackoffNanos;
    private long maximumRetryBackoffNanos;
    private long applyFailures;
    private long staleResults;
    private long resultsAccepted;
    private long resultsReleased;
    private long retirementsAccepted;
    private long resetsRequested;
    private long resetsAccepted;
    private long upsertedTextures;
    private long upsertedMaterials;
    private long upsertedMeshes;
    private long upsertedInstances;
    private long removedMeshes;
    private long removedInstances;
    private long timedApplyCompletions;
    private long untimedApplyCompletions;
    private RtLifecycleFailureCode lastFailureCode = RtLifecycleFailureCode.NONE;
    private String lastFailureType = "none";
    private RtLifecycleState observedLifecycleState = RtLifecycleState.NEW;
    private RtLifecycleFailureCode observedLifecycleFailure = RtLifecycleFailureCode.NONE;
    private int ticksUntilLifecycleSample;

    public RtSceneTransactionAssembler(
            RtSceneApplyGateway gateway,
            Predicate<RtSnapshotTaskStamp> validity
    ) {
        this(gateway, validity, DEFAULT_PENDING_RESULT_CAPACITY,
                DEFAULT_RETIREMENT_CAPACITY, DEFAULT_MAX_RESULTS_PER_TRANSACTION);
    }

    public RtSceneTransactionAssembler(
            RtSceneApplyGateway gateway,
            Predicate<RtSnapshotTaskStamp> validity,
            int pendingResultCapacity,
            int retirementCapacity,
            int maximumResultsPerTransaction
    ) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.validity = Objects.requireNonNull(validity, "validity");
        if (maximumResultsPerTransaction <= 0
                || maximumResultsPerTransaction > pendingResultCapacity) {
            throw new IllegalArgumentException("scene result capacities are invalid");
        }
        pendingResults = new RtSceneResultQueue(pendingResultCapacity);
        retirements = new RtSceneRetirementLedger(retirementCapacity);
        this.maximumResultsPerTransaction = maximumResultsPerTransaction;
    }

    public boolean canAcceptResult() {
        return !closed && !gateFailed && pendingResults.canOffer();
    }

    public boolean offer(RtAssetBuildResult result) {
        Objects.requireNonNull(result, "result");
        if (closed || gateFailed) return false;
        try {
            if (!validity.test(result.stamp())) {
                result.close();
                staleResults++;
                resultsReleased++;
                return true;
            }
        } catch (Throwable failure) {
            result.close();
            resultsReleased++;
            fail(RtLifecycleFailureCode.COMMAND_FAILED, failure);
            return true;
        }
        return pendingResults.offer(result);
    }

    public boolean offerRetirement(
            long sectionKey,
            long levelEpoch,
            long recordGeneration,
            RtSectionAssetIds ids
    ) {
        if (closed || gateFailed) return false;
        RtSceneRetirementLedger.Offer offer = retirements.offer(
                sectionKey, levelEpoch, recordGeneration, Objects.requireNonNull(ids, "ids")
        );
        if (offer == RtSceneRetirementLedger.Offer.BACKPRESSURE
                || offer == RtSceneRetirementLedger.Offer.CONFLICT) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED,
                    new IllegalStateException("scene retirement ledger rejected an exact owner"));
            return false;
        }
        return true;
    }

    public boolean retirementAccepted(long sectionKey, long levelEpoch, long recordGeneration) {
        return retirements.accepted(sectionKey, levelEpoch, recordGeneration);
    }

    public boolean consumeAcceptedRetirement(
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        return retirements.consumeAccepted(sectionKey, levelEpoch, recordGeneration);
    }

    public long acceptedResetCount() {
        return resetsAccepted;
    }

    /** Allocation-free G9 handoff; only exact apply completion advances this value. */
    public long acceptedSceneRevision() {
        return acceptedSceneRevision;
    }

    public boolean gateFailed() {
        return gateFailed;
    }

    /** Primitive hot-test/readiness counters avoid constructing a forty-field audit snapshot. */
    public long acceptedTransactionCount() {
        return transactionsAccepted;
    }

    public int openResultLeaseCount() {
        return openResultLeases();
    }

    /** Serializes reset after admitted work and discards only not-yet-admitted obsolete results. */
    public void requestReset() {
        if (closed || gateFailed) return;
        if (resetSequence == Long.MAX_VALUE) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED,
                    new IllegalStateException("scene reset sequence exhausted"));
            return;
        }
        resetSequence++;
        resetsRequested++;
        resetPending = true;
        resultsReleased += pendingResults.clearAndRelease();
        discardPrepared();
    }

    /** Performs bounded polling, assembly and admission work without waiting on Provider/GPU work. */
    public void tick(boolean blocked) {
        if (closed) return;
        semanticBlocked = blocked;
        completeInFlight();
        if (!gateFailed && inFlight == null) {
            if (prepared == null) prepared = buildNext();
            if (prepared != null) {
                if (retryNotBeforeNanos == 0L
                        || deadlineReached(System.nanoTime(), retryNotBeforeNanos)) {
                    admitPrepared();
                } else {
                    retryDeferredTicks++;
                }
            }
        }
        if (gateFailed) releaseTerminalResultDebt();
        if (++ticksUntilLifecycleSample >= IDLE_LIFECYCLE_SAMPLE_INTERVAL_TICKS
                && prepared == null && inFlight == null) {
            observeLifecycle();
        }
        RtTakeoverHud.publishScene(takeoverState());
    }

    public RtSceneGateSnapshot snapshot() {
        return new RtSceneGateSnapshot(
                takeoverState(), acceptedSceneRevision, nextSceneRevision,
                acceptedResourceGeneration, pendingResults.size(), pendingResults.maximumSize(),
                openResultLeases(), retirements.size(), retirements.acceptedCount(), prepared != null,
                inFlight != null, resetPending, transactionsBuilt, transactionsAdmitted,
                transactionsAccepted, admissionBackpressure, retryDeferredTicks,
                currentRetryBackoffNanos, maximumRetryBackoffNanos,
                applyFailures, staleResults,
                resultsAccepted, resultsReleased, retirementsAccepted, resetsRequested,
                resetsAccepted, upsertedTextures, upsertedMaterials, upsertedMeshes,
                upsertedInstances, removedMeshes, removedInstances,
                assemblyLatency.p95UpperBound(), assemblyLatency.maximum(),
                assemblyLatency.secondMaximum(), applyLatency.p95UpperBound(),
                applyLatency.maximum(), applyLatency.secondMaximum(),
                timedApplyCompletions, untimedApplyCompletions,
                applyQueueLatency.p95UpperBound(), applyQueueLatency.maximum(),
                applyQueueLatency.secondMaximum(), applyObservationLatency.p95UpperBound(),
                applyObservationLatency.maximum(), applyObservationLatency.secondMaximum(),
                applyWallLatency.p95UpperBound(), applyWallLatency.maximum(),
                applyWallLatency.secondMaximum(), lastFailureCode,
                lastFailureType, closed, gateFailed
        );
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        resultsReleased += pendingResults.clearAndRelease();
        discardPrepared();
        if (inFlight != null) {
            releaseBatch(inFlight);
            inFlight = null;
        }
        clearProviderRetry();
        retirements.clear();
        RtTakeoverHud.publishScene(gateFailed ? RtSceneTakeoverState.FAILED
                : RtSceneTakeoverState.HOST_ONLY);
    }

    private void completeInFlight() {
        if (inFlight == null) return;
        try {
            if (!inFlight.ticket.isDone()) return;
        } catch (Throwable failure) {
            failInFlight(inFlight, RtLifecycleFailureCode.COMMAND_FAILED, failure);
            return;
        }
        RtSceneTransactionBatch completed = inFlight;
        inFlight = null;
        try {
            recordApplyCompletion(completed, System.nanoTime());
        } catch (Throwable timingFailure) {
            recordUntimedApplyCompletion(completed, System.nanoTime());
            failCompletedBatch(completed, RtLifecycleFailureCode.COMMAND_FAILED, timingFailure);
            return;
        }
        Throwable failure;
        RayTracingRenderer.SceneUpdateResult result;
        try {
            failure = completed.ticket.failureNow();
            result = completed.ticket.resultNow();
        } catch (Throwable pollingFailure) {
            failCompletedBatch(completed, RtLifecycleFailureCode.COMMAND_FAILED, pollingFailure);
            return;
        }
        if (failure != null || result == null
                || result.acceptedSceneRevision() != completed.transaction.revision()) {
            RtLifecycleFailureCode failureCode = RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION;
            if (failure != null) {
                try {
                    failureCode = completed.ticket.completionFailureCode();
                } catch (Throwable classificationFailure) {
                    failCompletedBatch(
                            completed, RtLifecycleFailureCode.COMMAND_FAILED, classificationFailure
                    );
                    return;
                }
            }
            if (failureCode == RtLifecycleFailureCode.PROVIDER_BACKPRESSURE) {
                retirements.retry(completed.transaction.revision());
                completed.ticket = null;
                completed.admittedNanos = 0L;
                prepared = completed;
                admissionBackpressure++;
                scheduleProviderRetry();
                return;
            }
            failCompletedBatch(completed, failureCode,
                    failure == null
                            ? new IllegalStateException("apply result revision mismatch") : failure);
            return;
        }

        acceptedSceneRevision = result.acceptedSceneRevision();
        acceptedResourceGeneration = completed.reset ? completed.resourceGeneration
                : Math.max(acceptedResourceGeneration, completed.resourceGeneration);
        if (completed.reset && completed.resetSequence == resetSequence) resetPending = false;
        if (completed.reset) resetsAccepted++;
        retirementsAccepted += retirements.accepted(completed.transaction.revision());
        transactionsAccepted++;
        clearProviderRetry();
        resultsAccepted += completed.results.length;
        releaseBatch(completed);
    }

    private void admitPrepared() {
        if (observedLifecycleState != RtLifecycleState.READY && !observeLifecycle()) return;
        if (observedLifecycleState == RtLifecycleState.NEW
                || observedLifecycleState == RtLifecycleState.STARTING) return;
        if (observedLifecycleState != RtLifecycleState.READY) {
            failAndDiscardPrepared(observedLifecycleFailure,
                    new IllegalStateException("renderer lifecycle cannot accept scene work"));
            return;
        }
        RtSceneApplyGateway.ApplyTicket ticket;
        boolean accepted;
        try {
            ticket = Objects.requireNonNull(
                    gateway.apply(prepared.transaction), "scene apply ticket"
            );
            accepted = ticket.accepted();
        } catch (Throwable failure) {
            applyFailures++;
            failAndDiscardPrepared(RtLifecycleFailureCode.COMMAND_FAILED, failure);
            return;
        }
        if (!accepted) {
            RtLifecycleFailureCode rejection;
            try {
                rejection = Objects.requireNonNull(ticket.rejection(), "scene apply rejection");
            } catch (Throwable failure) {
                applyFailures++;
                failAndDiscardPrepared(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION, failure);
                return;
            }
            lastFailureCode = rejection;
            if (rejection == RtLifecycleFailureCode.NOT_READY
                    || rejection == RtLifecycleFailureCode.COMMAND_QUEUE_FULL) {
                admissionBackpressure++;
                return;
            }
            applyFailures++;
            failAndDiscardPrepared(rejection,
                    new IllegalStateException("scene apply admission rejected"));
            return;
        }
        prepared.ticket = ticket;
        prepared.admittedNanos = System.nanoTime();
        retirements.admitted(prepared.transaction.revision());
        inFlight = prepared;
        prepared = null;
        transactionsAdmitted++;
    }

    private RtSceneTransactionBatch buildNext() {
        // Idle client ticks are overwhelmingly common after world convergence. Avoid creating an
        // empty result array and Drain record when there is mechanically no scene work to build.
        if (!resetPending && pendingResults.size() == 0 && retirements.pendingCount() == 0) {
            return null;
        }
        int retirementBudget = resetPending ? 0
                : Math.min(retirements.pendingCount(), maximumResultsPerTransaction);
        RtSceneResultQueue.Drain drain = pendingResults.drainCurrent(
                validity, maximumResultsPerTransaction - retirementBudget
        );
        staleResults += drain.stale();
        resultsReleased += drain.released();
        resultsAccepted += drain.locallyAccepted();
        if (drain.failure() != null) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED, drain.failure());
            return null;
        }
        if (!resetPending && drain.results().length == 0 && retirements.pendingCount() == 0) {
            return null;
        }
        long revision = allocateRevision();
        if (gateFailed) {
            releaseResults(drain.results());
            return null;
        }
        try {
            RtSceneTransactionFactory.Built built = transactionFactory.build(
                    revision, resetPending, resetSequence, acceptedResourceGeneration,
                    drain.results(), retirements, maximumResultsPerTransaction
            );
            recordBuilt(built);
            return built.batch();
        } catch (Throwable failure) {
            retirements.rollback(revision);
            releaseResults(drain.results());
            fail(RtLifecycleFailureCode.SCENE_VALIDATION_REJECTED, failure);
            return null;
        }
    }

    private void recordBuilt(RtSceneTransactionFactory.Built built) {
        transactionsBuilt++;
        assemblyLatency.record(built.batch().assemblyNanos);
        upsertedTextures += built.textures();
        upsertedMaterials += built.materials();
        upsertedMeshes += built.meshes();
        upsertedInstances += built.instances();
        removedMeshes += built.removedMeshes();
        removedInstances += built.removedInstances();
    }

    private long allocateRevision() {
        if (revisionExhausted) {
            fail(RtLifecycleFailureCode.SCENE_REVISION_REJECTED,
                    new IllegalStateException("scene revision space exhausted"));
            return -1L;
        }
        long allocated = nextSceneRevision;
        if (allocated == Long.MAX_VALUE) revisionExhausted = true;
        else nextSceneRevision = allocated + 1L;
        return allocated;
    }

    private void failAndDiscardPrepared(RtLifecycleFailureCode code, Throwable failure) {
        discardPrepared();
        fail(code, failure);
    }

    private void discardPrepared() {
        if (prepared == null) return;
        retirements.rollback(prepared.transaction.revision());
        releaseBatch(prepared);
        prepared = null;
        clearProviderRetry();
    }

    /**
     * Backpressure means the Provider has already paid enough work to classify the transaction.
     * Retrying it in the same client tick re-enters full-scene validation/upload planning before
     * native capacity can change. Retain the exact immutable batch and apply a bounded exponential
     * delay; G7/G8 maintenance continues while this deadline is pending.
     */
    private void scheduleProviderRetry() {
        long next = currentRetryBackoffNanos == 0L
                ? INITIAL_PROVIDER_RETRY_BACKOFF_NANOS
                : Math.min(MAXIMUM_PROVIDER_RETRY_BACKOFF_NANOS,
                currentRetryBackoffNanos << 1);
        currentRetryBackoffNanos = next;
        maximumRetryBackoffNanos = Math.max(maximumRetryBackoffNanos, next);
        long now = System.nanoTime();
        retryNotBeforeNanos = now > Long.MAX_VALUE - next ? Long.MAX_VALUE : now + next;
    }

    private void clearProviderRetry() {
        retryNotBeforeNanos = 0L;
        currentRetryBackoffNanos = 0L;
    }

    private static boolean deadlineReached(long now, long deadline) {
        return now - deadline >= 0L;
    }

    private void releaseBatch(RtSceneTransactionBatch batch) {
        batch.closeResults();
        resultsReleased += batch.results.length;
    }

    private void releaseResults(RtAssetBuildResult[] results) {
        for (RtAssetBuildResult result : results) {
            if (result != null) {
                result.close();
                resultsReleased++;
            }
        }
    }

    private int openResultLeases() {
        int debt = pendingResults.size();
        if (prepared != null) debt += prepared.results.length;
        if (inFlight != null) debt += inFlight.results.length;
        return debt;
    }

    private void releaseTerminalResultDebt() {
        resultsReleased += pendingResults.clearAndRelease();
        discardPrepared();
    }

    private void failInFlight(
            RtSceneTransactionBatch batch,
            RtLifecycleFailureCode code,
            Throwable failure
    ) {
        inFlight = null;
        recordUntimedApplyCompletion(batch, System.nanoTime());
        failCompletedBatch(batch, code, failure);
    }

    private void recordApplyCompletion(RtSceneTransactionBatch batch, long observedNanos) {
        long wallNanos = elapsed(batch.admittedNanos, observedNanos);
        if (!batch.ticket.commandTimingAvailable()) {
            applyLatency.record(wallNanos);
            applyWallLatency.record(wallNanos);
            untimedApplyCompletions++;
            return;
        }

        long queueNanos = batch.ticket.commandQueueNanos();
        long executionNanos = batch.ticket.commandExecutionNanos();
        long completedNanos = batch.ticket.commandCompletedNanos();
        if (queueNanos < 0L || executionNanos < 0L) {
            throw new IllegalStateException("negative renderer command timing");
        }
        applyQueueLatency.record(queueNanos);
        applyLatency.record(executionNanos);
        applyObservationLatency.record(elapsed(completedNanos, observedNanos));
        applyWallLatency.record(wallNanos);
        timedApplyCompletions++;
    }

    private void recordUntimedApplyCompletion(RtSceneTransactionBatch batch, long observedNanos) {
        long wallNanos = elapsed(batch.admittedNanos, observedNanos);
        applyLatency.record(wallNanos);
        applyWallLatency.record(wallNanos);
        untimedApplyCompletions++;
    }

    private static long elapsed(long startNanos, long endNanos) {
        long value = endNanos - startNanos;
        return value < 0L ? Long.MAX_VALUE : value;
    }

    private void failCompletedBatch(
            RtSceneTransactionBatch batch,
            RtLifecycleFailureCode code,
            Throwable failure
    ) {
        retirements.rollback(batch.transaction.revision());
        releaseBatch(batch);
        applyFailures++;
        fail(code, failure);
    }

    private void fail(RtLifecycleFailureCode code, Throwable failure) {
        clearProviderRetry();
        gateFailed = true;
        lastFailureCode = code == null || code == RtLifecycleFailureCode.NONE
                ? RtLifecycleFailureCode.COMMAND_FAILED : code;
        lastFailureType = failure == null ? "unknown" : failure.getClass().getName();
    }

    private RtSceneTakeoverState takeoverState() {
        if (gateFailed) return RtSceneTakeoverState.FAILED;
        if (observedLifecycleState == RtLifecycleState.FAILED) return RtSceneTakeoverState.FAILED;
        if (semanticBlocked) return RtSceneTakeoverState.BLOCKED;
        return acceptedSceneRevision >= 0L
                ? RtSceneTakeoverState.SCENE_ACCEPTED : RtSceneTakeoverState.HOST_ONLY;
    }

    private boolean observeLifecycle() {
        try {
            RtLifecycleSnapshot lifecycle = Objects.requireNonNull(
                    gateway.lifecycleSnapshot(), "scene gateway lifecycle snapshot"
            );
            observedLifecycleState = lifecycle.state();
            observedLifecycleFailure = lifecycle.activeFailure().code();
            ticksUntilLifecycleSample = 0;
            return true;
        } catch (Throwable failure) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED, failure);
            return false;
        }
    }
}
