package top.ceroxe.mcvulkanrt.integration.scene;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetIds;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleSnapshot;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleState;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtProviderStatus;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;

import java.util.Objects;
import java.util.function.Predicate;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneCompiler;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneCompilerStatus;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneDelta;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorModelOwnerKind;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneCompiler;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneCompilerStatus;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneDelta;

/** Client-thread G8 owner for bounded batching, exact apply acceptance and lease release. */
public final class RtSceneTransactionAssembler implements AutoCloseable {
    public static final int DEFAULT_PENDING_RESULT_CAPACITY = 1 << 10;
    public static final int DEFAULT_RETIREMENT_CAPACITY = 1 << 12;
    public static final int DEFAULT_MAX_RESULTS_PER_TRANSACTION = 256;
    public static final int DEFAULT_TEXTURE_UPDATE_CAPACITY = 1 << 12;
    private static final int IDLE_LIFECYCLE_SAMPLE_INTERVAL_TICKS = 32;
    private static final long INITIAL_PROVIDER_RETRY_BACKOFF_NANOS = 1_000_000L;
    private static final long MAXIMUM_PROVIDER_RETRY_BACKOFF_NANOS = 50_000_000L;

    private final RtSceneApplyGateway gateway;
    private final Predicate<RtSnapshotTaskStamp> validity;
    private final RtSceneResultQueue pendingResults;
    private final RtSceneRetirementLedger retirements;
    private final RtSceneTextureUpdateQueue textureUpdates;
    private final RtSceneMeshResidencyLedger meshResidency = new RtSceneMeshResidencyLedger();
    private final RtSceneTransactionFactory transactionFactory = new RtSceneTransactionFactory();
    private final RtSceneLatencyHistogram assemblyLatency = new RtSceneLatencyHistogram();
    private final RtSceneLatencyHistogram applyQueueLatency = new RtSceneLatencyHistogram();
    private final RtSceneLatencyHistogram applyLatency = new RtSceneLatencyHistogram();
    private final RtSceneLatencyHistogram applyObservationLatency = new RtSceneLatencyHistogram();
    private final RtSceneLatencyHistogram applyWallLatency = new RtSceneLatencyHistogram();
    private final int maximumResultsPerTransaction;
    private RtActorSceneCompiler actorCompiler;
    private RtTransientSceneCompiler transientCompiler;
    private RtSceneSectionResidencyObserver sectionResidencyObserver =
            RtSceneSectionResidencyObserver.NOOP;

    private RtSceneTransactionBatch prepared;
    private RtSceneTransactionBatch inFlight;
    private long acceptedSceneRevision = -1L;
    private long nextSceneRevision;
    private long acceptedResourceGeneration;
    // This is intentionally distinct from the reset target/current resource epoch. A reset may
    // be accepted before any Section asset has supplied the texture/material reference closure.
    private long acceptedSectionResourceClosureGeneration;
    private long acceptedDynamicEnvironmentRevision;
    private long acceptedDynamicEnvironmentLevelEpoch;
    private long actorSatisfiedEnvironmentRevision;
    private long actorSatisfiedEnvironmentLevelEpoch;
    private long transientSatisfiedEnvironmentRevision;
    private long transientSatisfiedEnvironmentLevelEpoch;
    private long transientBlockerKindMask;
    private RtTransientSceneCompilerStatus transientBlockerStatus;
    private RtActorSceneCompilerStatus actorBlockerStatus;
    private long resetTargetResourceGeneration;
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
    private long textureUpdatesDiscardedOnClose;
    private long timedApplyCompletions;
    private long untimedApplyCompletions;
    private RtLifecycleFailureCode lastFailureCode = RtLifecycleFailureCode.NONE;
    private String lastFailureType = "none";
    private String lastFailureDetail = "none";
    private RtLifecycleState observedLifecycleState = RtLifecycleState.NEW;
    private RtProviderStatus observedProviderStatus = RtProviderStatus.UNKNOWN;
    private RtLifecycleFailureCode observedLifecycleFailure = RtLifecycleFailureCode.NONE;
    private String observedLifecycleFailureType = "none";
    private String observedLifecycleFailureDetail = "none";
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
        textureUpdates = new RtSceneTextureUpdateQueue(DEFAULT_TEXTURE_UPDATE_CAPACITY);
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

    public boolean offerAnimatedTexture(long resourceGeneration, top.ceroxe.rt.renderer.api.TextureAsset texture) {
        if (closed || gateFailed) return false;
        return textureUpdates.offer(resourceGeneration, texture);
    }

    public void installActorCompiler(RtActorSceneCompiler compiler) {
        if (actorCompiler != null) throw new IllegalStateException("actor compiler installed twice");
        actorCompiler = Objects.requireNonNull(compiler, "compiler");
    }

    public void installTransientCompiler(RtTransientSceneCompiler compiler) {
        if (transientCompiler != null) {
            throw new IllegalStateException("transient compiler installed twice");
        }
        transientCompiler = Objects.requireNonNull(compiler, "compiler");
    }

    public void installSectionResidencyObserver(RtSceneSectionResidencyObserver observer) {
        if (sectionResidencyObserver != RtSceneSectionResidencyObserver.NOOP) {
            throw new IllegalStateException("Section residency observer installed twice");
        }
        sectionResidencyObserver = Objects.requireNonNull(observer, "observer");
    }

    public boolean hasOpenResultFor(
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        if (pendingResults.contains(sectionKey, levelEpoch, recordGeneration)) return true;
        return batchContains(prepared, sectionKey, levelEpoch, recordGeneration)
                || batchContains(inFlight, sectionKey, levelEpoch, recordGeneration);
    }

    public void actorFrameNoChanges(long environmentRevision, long environmentLevelEpoch) {
        if (closed || gateFailed || environmentRevision <= 0L || environmentLevelEpoch <= 0L) return;
        if (environmentRevision < actorSatisfiedEnvironmentRevision) {
            fail(RtLifecycleFailureCode.SUBMISSION_ORDER_REJECTED,
                    new IllegalStateException("actor no-change environment revision regressed"));
            return;
        }
        actorSatisfiedEnvironmentRevision = environmentRevision;
        actorSatisfiedEnvironmentLevelEpoch = environmentLevelEpoch;
        actorBlockerStatus = null;
        promoteDynamicEnvironmentIfReady();
    }

    public void actorFrameBlocked(
            long environmentRevision,
            long environmentLevelEpoch,
            RtActorSceneCompilerStatus status
    ) {
        if (closed || gateFailed || environmentRevision <= 0L || environmentLevelEpoch <= 0L) return;
        actorBlockerStatus = Objects.requireNonNull(status, "status");
    }

    public void transientFrameNoChanges(long environmentRevision, long environmentLevelEpoch) {
        if (closed || gateFailed || environmentRevision <= 0L || environmentLevelEpoch <= 0L) return;
        if (environmentRevision < transientSatisfiedEnvironmentRevision) {
            fail(RtLifecycleFailureCode.SUBMISSION_ORDER_REJECTED,
                    new IllegalStateException("transient environment revision regressed"));
            return;
        }
        transientSatisfiedEnvironmentRevision = environmentRevision;
        transientSatisfiedEnvironmentLevelEpoch = environmentLevelEpoch;
        transientBlockerStatus = null;
        transientBlockerKindMask = 0L;
        promoteDynamicEnvironmentIfReady();
    }

    public void transientFrameBlocked(
            long environmentRevision,
            long environmentLevelEpoch,
            RtTransientSceneCompilerStatus status,
            long payloadKindMask
    ) {
        if (closed || gateFailed || environmentRevision <= 0L || environmentLevelEpoch <= 0L) return;
        transientBlockerStatus = Objects.requireNonNull(status, "status");
        transientBlockerKindMask = payloadKindMask;
    }

    public boolean retireActorOwner(
            RtActorModelOwnerKind kind, long ownerKey, long ownerGeneration
    ) {
        return actorCompiler != null && actorCompiler.retireOwner(kind, ownerKey, ownerGeneration);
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

    public long acceptedDynamicEnvironmentRevision() {
        return acceptedDynamicEnvironmentRevision;
    }

    public long acceptedDynamicEnvironmentLevelEpoch() {
        return acceptedDynamicEnvironmentLevelEpoch;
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
        requestReset(Math.max(acceptedResourceGeneration, 0L));
    }

    public void requestReset(long targetResourceGeneration) {
        if (closed || gateFailed) return;
        if (targetResourceGeneration < 0L) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED,
                    new IllegalArgumentException("reset resource generation is negative"));
            return;
        }
        if (resetSequence == Long.MAX_VALUE) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED,
                    new IllegalStateException("scene reset sequence exhausted"));
            return;
        }
        resetSequence++;
        resetTargetResourceGeneration = targetResourceGeneration;
        resetsRequested++;
        resetPending = true;
        resultsReleased += pendingResults.clearAndRelease();
        discardPrepared();
    }

    /** Performs bounded polling, assembly and admission work without waiting on Provider/GPU work. */
    public void tick(boolean blocked) {
        if (closed) return;
        semanticBlocked = blocked || actorBlockerStatus != null || transientBlockerStatus != null;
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
                acceptedResourceGeneration, acceptedSectionResourceClosureGeneration,
                acceptedDynamicEnvironmentRevision,
                acceptedDynamicEnvironmentLevelEpoch, actorSatisfiedEnvironmentRevision,
                transientSatisfiedEnvironmentRevision, transientBlockerKindMask,
                actorBlockerStatus == null ? "NONE" : actorBlockerStatus.name(),
                transientBlockerStatus == null ? "NONE" : transientBlockerStatus.name(),
                textureUpdates.size(), textureUpdates.maximumSize(),
                textureUpdates.coalesced(), textureUpdates.backpressure(),
                textureUpdates.staleGenerations(), textureUpdatesDiscardedOnClose,
                pendingResults.size(), pendingResults.maximumSize(),
                openResultLeases(), retirements.size(), retirements.acceptedCount(), prepared != null,
                inFlight != null, resetPending, transactionsBuilt, transactionsAdmitted,
                transactionsAccepted, admissionBackpressure, retryDeferredTicks,
                currentRetryBackoffNanos, maximumRetryBackoffNanos,
                applyFailures, staleResults,
                resultsAccepted, resultsReleased, retirementsAccepted, resetsRequested,
                resetsAccepted, upsertedTextures, upsertedMaterials, upsertedMeshes,
                upsertedInstances, removedMeshes, removedInstances,
                meshResidency.entries(), meshResidency.maximumEntries(),
                meshResidency.retainedBytes(), meshResidency.maximumRetainedBytes(),
                meshResidency.upserts(), meshResidency.replacements(), meshResidency.removals(),
                meshResidency.removalMisses(), meshResidency.resets(),
                assemblyLatency.p95UpperBound(), assemblyLatency.maximum(),
                assemblyLatency.secondMaximum(), applyLatency.p95UpperBound(),
                applyLatency.maximum(), applyLatency.secondMaximum(),
                timedApplyCompletions, untimedApplyCompletions,
                applyQueueLatency.p95UpperBound(), applyQueueLatency.maximum(),
                applyQueueLatency.secondMaximum(), applyObservationLatency.p95UpperBound(),
                applyObservationLatency.maximum(), applyObservationLatency.secondMaximum(),
                applyWallLatency.p95UpperBound(), applyWallLatency.maximum(),
                applyWallLatency.secondMaximum(),
                observedLifecycleState, observedProviderStatus, observedLifecycleFailure,
                observedLifecycleFailureType, observedLifecycleFailureDetail,
                lastFailureCode,
                lastFailureType, lastFailureDetail,
                actorCompiler == null ? null : actorCompiler.snapshot(),
                transientCompiler == null ? null : transientCompiler.snapshot(),
                closed, gateFailed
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
        textureUpdatesDiscardedOnClose += textureUpdates.size();
        textureUpdates.clear();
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

        // Every fallible local precondition is checked before admission. Once Provider accepts,
        // publishing local ledgers must be an ordered, non-rollbackable commit of the same fact.
        if (completed.actorDelta != null) {
            if (!actorCompiler.acceptPrepared(completed.actorDelta.environmentRevision())) {
                throw new IllegalStateException("prevalidated actor acceptance ledger diverged");
            }
        } else if (completed.reset && completed.resetSequence == resetSequence
                && actorCompiler != null) {
            if (!actorCompiler.resetAfterAcceptedSceneReset(completed.resourceGeneration)) {
                throw new IllegalStateException("prevalidated actor reset ledger diverged");
            }
        }
        if (completed.transientDelta != null) {
            if (!transientCompiler.acceptPrepared(
                    completed.transientDelta.environmentRevision())) {
                throw new IllegalStateException("prevalidated transient acceptance ledger diverged");
            }
        } else if (completed.reset && completed.resetSequence == resetSequence
                && transientCompiler != null) {
            if (!transientCompiler.resetAfterAcceptedSceneReset(completed.resourceGeneration)) {
                throw new IllegalStateException("prevalidated transient reset ledger diverged");
            }
        }
        if (completed.actorDelta != null) {
            actorSatisfiedEnvironmentRevision = completed.actorDelta.environmentRevision();
            actorSatisfiedEnvironmentLevelEpoch = completed.actorDelta.environmentLevelEpoch();
            actorBlockerStatus = null;
        }
        if (completed.transientDelta != null) {
            transientSatisfiedEnvironmentRevision =
                    completed.transientDelta.environmentRevision();
            transientSatisfiedEnvironmentLevelEpoch =
                    completed.transientDelta.environmentLevelEpoch();
            transientBlockerStatus = null;
            transientBlockerKindMask = 0L;
        }
        if (completed.publishesSectionResourceClosure) {
            acceptedResourceGeneration = completed.resourceGeneration;
            acceptedSectionResourceClosureGeneration = completed.resourceGeneration;
        } else if (completed.reset) {
            // The reset target is only a generation boundary. Do not let it authorize animation
            // updates that would be accepted before their material references exist.
            acceptedResourceGeneration = 0L;
            acceptedSectionResourceClosureGeneration = 0L;
        }
        if (completed.reset && completed.resetSequence == resetSequence) {
            resetPending = false;
            actorSatisfiedEnvironmentRevision = 0L;
            actorSatisfiedEnvironmentLevelEpoch = 0L;
            transientSatisfiedEnvironmentRevision = 0L;
            transientSatisfiedEnvironmentLevelEpoch = 0L;
            acceptedDynamicEnvironmentRevision = 0L;
            acceptedDynamicEnvironmentLevelEpoch = 0L;
            actorBlockerStatus = null;
            transientBlockerStatus = null;
            transientBlockerKindMask = 0L;
        }
        acceptedSceneRevision = result.acceptedSceneRevision();
        promoteDynamicEnvironmentIfReady();
        retirementsAccepted += retirements.accepted(
                completed.transaction.revision(), meshResidency, completed.reset,
                sectionResidencyObserver
        );
        if (completed.reset) {
            resetsAccepted++;
            meshResidency.reset();
            sectionResidencyObserver.acceptedReset();
        }
        meshResidency.acceptResults(completed);
        for (RtAssetBuildResult accepted : completed.results) {
            sectionResidencyObserver.acceptedResult(accepted);
        }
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
        if (!validatePreparedLocalAcceptance()) return;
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
        boolean animationReady = !resetPending && textureUpdates.size() != 0
                && acceptedResourceGeneration != 0L
                && acceptedResourceGeneration == acceptedSectionResourceClosureGeneration;
        RtActorSceneDelta actorDelta = resetPending || actorCompiler == null
                ? null : actorCompiler.preparedDelta();
        RtTransientSceneDelta transientDelta = resetPending || transientCompiler == null
                ? null : transientCompiler.preparedDelta();
        if (!resetPending && pendingResults.size() == 0 && retirements.pendingCount() == 0
                && !animationReady && actorDelta == null && transientDelta == null) {
            return null;
        }
        int retirementBudget = resetPending ? 0
                : Math.min(retirements.pendingCount(), maximumResultsPerTransaction);
        RtSceneResultQueue.Drain drain = pendingResults.drainCurrent(
                validity, sectionResidencyObserver,
                maximumResultsPerTransaction - retirementBudget
        );
        long batchResourceGeneration = resourceGeneration(drain.results());
        long textureTargetGeneration = batchResourceGeneration != 0L
                ? batchResourceGeneration
                : !resetPending && acceptedResourceGeneration != 0L
                        && acceptedResourceGeneration == acceptedSectionResourceClosureGeneration
                ? acceptedResourceGeneration : 0L;
        RtSceneTextureUpdateQueue.Drain textureDrain = textureUpdates.drain(
                textureTargetGeneration, maximumResultsPerTransaction);
        staleResults += drain.stale();
        resultsReleased += drain.released();
        resultsAccepted += drain.locallyAccepted();
        if (drain.failure() != null) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED, drain.failure());
            return null;
        }
        if (!resetPending && drain.results().length == 0 && retirements.pendingCount() == 0
                && textureDrain.textures().length == 0 && actorDelta == null
                && transientDelta == null) {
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
                    acceptedSectionResourceClosureGeneration,
                    resetTargetResourceGeneration,
                    drain.results(), textureDrain.textures(), textureDrain.resourceGeneration(),
                    actorDelta, transientDelta,
                    retirements, maximumResultsPerTransaction
            );
            recordBuilt(built);
            return built.batch();
        } catch (Throwable failure) {
            retirements.rollback(revision);
            textureUpdates.requeueIfAbsent(
                    textureDrain.resourceGeneration(), textureDrain.textures());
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

    private static long resourceGeneration(RtAssetBuildResult[] results) {
        long generation = 0L;
        for (RtAssetBuildResult result : results) {
            if (result.empty()) continue;
            long candidate = result.stamp().resources().assetResources().generation();
            if (generation == 0L) generation = candidate;
            else if (generation != candidate) {
                throw new IllegalStateException("one scene batch crossed resource generations");
            }
        }
        return generation;
    }

    private static boolean batchContains(
            RtSceneTransactionBatch batch,
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        if (batch == null) return false;
        for (RtAssetBuildResult result : batch.results) {
            RtSnapshotTaskStamp stamp = result.stamp();
            if (stamp.key() == sectionKey && stamp.levelEpoch() == levelEpoch
                    && stamp.recordGeneration() == recordGeneration) return true;
        }
        return false;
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
        textureUpdates.requeueIfAbsent(
                prepared.textureUpdateGeneration, prepared.textureUpdates);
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
        lastFailureDetail = boundedFailureDetail(failure);
        if (actorCompiler != null) actorCompiler.discardPreparedAndClose();
        if (transientCompiler != null) transientCompiler.discardPreparedAndClose();
    }

    /** Cold-path causal breadcrumb retained after the submission lane has stopped. */
    private static String boundedFailureDetail(Throwable failure) {
        if (failure == null) return "unknown";
        StringBuilder detail = new StringBuilder(256);
        Throwable cursor = failure;
        for (int depth = 0; cursor != null && depth < 4; depth++, cursor = cursor.getCause()) {
            if (depth != 0) detail.append(" <- ");
            detail.append(cursor.getClass().getSimpleName());
            String message = cursor.getMessage();
            if (message != null && !message.isBlank()) detail.append(": ").append(message);
            if (detail.length() >= 512) {
                detail.setLength(512);
                break;
            }
        }
        return detail.toString();
    }

    private boolean hasActorBatchDebt() {
        return actorCompiler != null && actorCompiler.preparedDelta() != null
                || prepared != null && prepared.actorDelta != null
                || inFlight != null && inFlight.actorDelta != null;
    }

    private boolean hasTransientBatchDebt() {
        return transientCompiler != null && transientCompiler.preparedDelta() != null
                || prepared != null && prepared.transientDelta != null
                || inFlight != null && inFlight.transientDelta != null;
    }

    private boolean validatePreparedLocalAcceptance() {
        if (!meshResidency.canAccept(prepared, retirements)) {
            failAndDiscardPrepared(RtLifecycleFailureCode.SCENE_RESIDENCY_CAPACITY_EXHAUSTED,
                    new IllegalStateException("accepted Section mesh residency capacity exhausted"));
            return false;
        }
        if (prepared.actorDelta != null && (actorCompiler == null
                || !actorCompiler.canAcceptPrepared(prepared.actorDelta.environmentRevision()))) {
            failAndDiscardPrepared(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    new IllegalStateException("actor delta acceptance precondition diverged"));
            return false;
        }
        if (prepared.transientDelta != null && (transientCompiler == null
                || !transientCompiler.canAcceptPrepared(
                prepared.transientDelta.environmentRevision()))) {
            failAndDiscardPrepared(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    new IllegalStateException("transient delta acceptance precondition diverged"));
            return false;
        }
        if (prepared.reset && prepared.resetSequence == resetSequence
                && actorCompiler != null
                && !actorCompiler.canResetAfterAcceptedSceneReset(prepared.resourceGeneration)) {
            failAndDiscardPrepared(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    new IllegalStateException("actor reset acceptance precondition diverged"));
            return false;
        }
        if (prepared.reset && prepared.resetSequence == resetSequence
                && transientCompiler != null
                && !transientCompiler.canResetAfterAcceptedSceneReset(
                prepared.resourceGeneration)) {
            failAndDiscardPrepared(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    new IllegalStateException("transient reset acceptance precondition diverged"));
            return false;
        }
        return true;
    }

    private void promoteDynamicEnvironmentIfReady() {
        if (acceptedSceneRevision < 0L || hasActorBatchDebt() || hasTransientBatchDebt()) return;
        if (actorSatisfiedEnvironmentRevision <= acceptedDynamicEnvironmentRevision
                || actorSatisfiedEnvironmentRevision != transientSatisfiedEnvironmentRevision
                || actorSatisfiedEnvironmentLevelEpoch != transientSatisfiedEnvironmentLevelEpoch) return;
        if (transientCompiler != null
                && !transientCompiler.pinAcceptedFramePrimitivePublication(
                actorSatisfiedEnvironmentRevision)) {
            fail(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    new IllegalStateException(
                            "accepted dynamic environment lacks its exact frame primitive publication"
                    ));
            return;
        }
        acceptedDynamicEnvironmentRevision = actorSatisfiedEnvironmentRevision;
        acceptedDynamicEnvironmentLevelEpoch = actorSatisfiedEnvironmentLevelEpoch;
    }

    public boolean dynamicSemanticBlocked() {
        return actorBlockerStatus != null || transientBlockerStatus != null;
    }

    private RtSceneTakeoverState takeoverState() {
        if (gateFailed) return RtSceneTakeoverState.FAILED;
        if (observedLifecycleState == RtLifecycleState.FAILED) return RtSceneTakeoverState.FAILED;
        if (semanticBlocked) return RtSceneTakeoverState.BLOCKED;
        // A reset/empty bootstrap transaction is not a rendered-world takeover. Requiring the
        // accepted resource closure prevents the HUD and G8 diagnostics from reporting green
        // before Minecraft has produced a real world generation for the Provider scene.
        return acceptedSceneRevision >= 0L
                && acceptedResourceGeneration > 0L
                && acceptedSectionResourceClosureGeneration > 0L
                ? RtSceneTakeoverState.SCENE_ACCEPTED : RtSceneTakeoverState.HOST_ONLY;
    }

    private boolean observeLifecycle() {
        try {
            RtLifecycleSnapshot lifecycle = Objects.requireNonNull(
                    gateway.lifecycleSnapshot(), "scene gateway lifecycle snapshot"
            );
            observedLifecycleState = lifecycle.state();
            observedProviderStatus = lifecycle.providerStatus();
            observedLifecycleFailure = lifecycle.activeFailure().code();
            observedLifecycleFailureType = lifecycle.activeFailure().exceptionType().isBlank()
                    ? "none" : lifecycle.activeFailure().exceptionType();
            observedLifecycleFailureDetail = lifecycle.activeFailure().boundedMessage().isBlank()
                    ? "none" : lifecycle.activeFailure().boundedMessage();
            ticksUntilLifecycleSample = 0;
            return true;
        } catch (Throwable failure) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED, failure);
            return false;
        }
    }
}
