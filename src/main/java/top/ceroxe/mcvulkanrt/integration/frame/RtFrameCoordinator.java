package top.ceroxe.mcvulkanrt.integration.frame;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTakeoverState;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHud;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DepthProjectionState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;
import top.ceroxe.rt.renderer.api.HistoryResetReason;
import top.ceroxe.rt.renderer.api.LightmapState;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

import java.util.Objects;
import java.util.concurrent.locks.LockSupport;

/** Client-render-thread G9 owner for frame admission and completed-lease causality. */
public final class RtFrameCoordinator implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G9");
    public static final int DEFAULT_LEDGER_CAPACITY = 1 << 12;
    private static final long CLOSE_POLL_TIMEOUT_NANOS = 5_000_000_000L;

    private final RtFrameGateway gateway;
    private final RtFrameLeaseSink leaseSink;
    private final RtFrameAdmissionLedger ledger;
    private final RtFramePrimitiveCommitSink primitiveCommitSink;
    private final RtFrameLatencyHistogram submitLatency = new RtFrameLatencyHistogram();
    private final RtFrameLatencyHistogram pollLatency = new RtFrameLatencyHistogram();
    private RenderFrameRequest preparedRequest;
    private long preparedPrimitivePublicationId;
    private RtFrameGateway.Ticket<RayTracingRenderer.FrameSubmissionAttempt> submitTicket;
    private RtFrameGateway.Ticket<VulkanFrameInterop.FramePollResult> pollTicket;
    private long submitAdmittedNanos;
    private long pollAdmittedNanos;
    private CameraState previousCamera;
    private int previousWidth;
    private int previousHeight;
    private long previousSceneResetCount = -1L;
    private long nextFrameSequence;
    private long requestsBuilt;
    private long capturesStaged;
    private long capturesCommitted;
    private long capturesAborted;
    private long projectionBlockedFrames;
    private String lastProjectionBlocker = "none";
    private long submissionsAdmitted;
    private long framesScheduled;
    private long providerDeferred;
    private long admissionBackpressure;
    private long ledgerBackpressure;
    private long semanticBlockedSkips;
    private long preparedRequestsCancelledForSemanticBlock;
    private long replacementWarmupSkips;
    private long dynamicHandoffSkips;
    private long preparedRequestsCancelledForReadinessBlock;
    private long pollCommands;
    private long pollNotReady;
    private long completedLeases;
    private long leasesClosed;
    private long leasesTransferred;
    private long supersededFrames;
    private long shutdownTransferredScheduledFrames;
    private long shutdownTransferredCommands;
    private int maximumScheduledDebt;
    private long lastScheduledSequence = -1L;
    private long lastScheduledSceneRevision = -1L;
    private long lastCompletedSequence = -1L;
    private long lastRenderedSceneRevision = -1L;
    private long lastResourceId = -1L;
    private long latestStagedEnvironmentLevelEpoch;
    private long latestStagedEnvironmentRevision;
    private long acceptedDynamicEnvironmentLevelEpoch;
    private long acceptedDynamicEnvironmentRevision;
    private long dynamicEnvironmentRevisionLag;
    private int handoffBufferedFrames;
    private int maximumHandoffBufferedFrames;
    private long handoffFrameHits;
    private long handoffFrameMisses;
    private long handoffFrameEvictions;
    private long lastOwnedEnvironmentLevelEpoch;
    private long lastOwnedEnvironmentRevision;
    private RtLifecycleFailureCode lastFailureCode = RtLifecycleFailureCode.NONE;
    private String lastFailureType = "none";
    private String lastFailureMessage = "none";
    private boolean closed;
    private boolean gateFailed;

    public RtFrameCoordinator(RtFrameGateway gateway) {
        this(gateway, RtFrameLeaseSink.unavailable(), DEFAULT_LEDGER_CAPACITY);
    }

    public RtFrameCoordinator(RtFrameGateway gateway, int ledgerCapacity) {
        this(gateway, RtFrameLeaseSink.unavailable(), ledgerCapacity);
    }

    public RtFrameCoordinator(RtFrameGateway gateway, RtFrameLeaseSink leaseSink) {
        this(gateway, leaseSink, DEFAULT_LEDGER_CAPACITY);
    }

    public RtFrameCoordinator(
            RtFrameGateway gateway,
            RtFrameLeaseSink leaseSink,
            int ledgerCapacity
    ) {
        this(gateway, leaseSink, RtFramePrimitiveCommitSink.unavailable(), ledgerCapacity);
    }

    public RtFrameCoordinator(
            RtFrameGateway gateway,
            RtFrameLeaseSink leaseSink,
            RtFramePrimitiveCommitSink primitiveCommitSink,
            int ledgerCapacity
    ) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.leaseSink = Objects.requireNonNull(leaseSink, "leaseSink");
        this.primitiveCommitSink = Objects.requireNonNull(
                primitiveCommitSink, "primitiveCommitSink"
        );
        ledger = new RtFrameAdmissionLedger(ledgerCapacity);
    }

    public boolean capture(
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            long acceptedSceneRevision,
            long acceptedSceneResetCount,
            boolean semanticBlocked,
            boolean upstreamFailed
    ) {
        return capture(width, height, camera, environment, lightmap, fog, acceptedSceneRevision,
                acceptedSceneResetCount,
                semanticBlocked ? RtFrameBlockReason.SEMANTIC : RtFrameBlockReason.NONE,
                upstreamFailed, FramePrimitiveBatch.empty(), 0L);
    }

    public synchronized boolean capture(
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            long acceptedSceneRevision,
            long acceptedSceneResetCount,
            RtFrameBlockReason blockReason,
            boolean upstreamFailed
    ) {
        return capture(width, height, camera, environment, lightmap, fog, acceptedSceneRevision,
                acceptedSceneResetCount, blockReason, upstreamFailed,
                FramePrimitiveBatch.empty(), 0L);
    }

    public synchronized boolean capture(
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            long acceptedSceneRevision,
            long acceptedSceneResetCount,
            RtFrameBlockReason blockReason,
            boolean upstreamFailed,
            FramePrimitiveBatch primitiveBatch,
            long primitivePublicationId
    ) {
        return capture(
                width, height, camera, environment, lightmap, fog,
                acceptedSceneRevision, acceptedSceneResetCount, blockReason, upstreamFailed,
                primitiveBatch, primitivePublicationId, 0L, 0L,
                DepthProjectionState.unknown()
        );
    }

    /** Compatibility overload for direct G9 callers that do not publish depth projection. */
    public synchronized boolean capture(
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            long acceptedSceneRevision,
            long acceptedSceneResetCount,
            RtFrameBlockReason blockReason,
            boolean upstreamFailed,
            FramePrimitiveBatch primitiveBatch,
            long primitivePublicationId,
            long environmentLevelEpoch,
            long environmentRevision
    ) {
        return capture(
                width, height, camera, environment, lightmap, fog,
                acceptedSceneRevision, acceptedSceneResetCount, blockReason, upstreamFailed,
                primitiveBatch, primitivePublicationId, environmentLevelEpoch, environmentRevision,
                DepthProjectionState.unknown()
        );
    }

    public synchronized boolean capture(
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            long acceptedSceneRevision,
            long acceptedSceneResetCount,
            RtFrameBlockReason blockReason,
            boolean upstreamFailed,
            long environmentLevelEpoch,
            long environmentRevision
    ) {
        return capture(
                width, height, camera, environment, lightmap, fog,
                acceptedSceneRevision, acceptedSceneResetCount, blockReason, upstreamFailed,
                FramePrimitiveBatch.empty(), 0L, environmentLevelEpoch, environmentRevision,
                DepthProjectionState.unknown()
        );
    }

    public synchronized boolean capture(
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            long acceptedSceneRevision,
            long acceptedSceneResetCount,
            RtFrameBlockReason blockReason,
            boolean upstreamFailed,
            FramePrimitiveBatch primitiveBatch,
            long primitivePublicationId,
            long environmentLevelEpoch,
            long environmentRevision,
            DepthProjectionState depthProjection
    ) {
        if (closed) return false;
        Objects.requireNonNull(blockReason, "blockReason");
        Objects.requireNonNull(depthProjection, "depthProjection");
        boolean identifiesEnvironment = environmentLevelEpoch != 0L || environmentRevision != 0L;
        if (identifiesEnvironment
                && (environmentLevelEpoch <= 0L || environmentRevision <= 0L)) {
            throw new IllegalArgumentException(
                    "environment handoff epoch and revision must both be positive"
            );
        }
        completeSubmit();
        completePoll();
        if (upstreamFailed && !gateFailed) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED,
                    new IllegalStateException("upstream scene gate failed"));
        }
        boolean blocked = blockReason != RtFrameBlockReason.NONE;
        if (!gateFailed && blocked) {
            if (blockReason == RtFrameBlockReason.SEMANTIC) semanticBlockedSkips++;
            if (blockReason == RtFrameBlockReason.REPLACEMENT_WARMUP) replacementWarmupSkips++;
            if (blockReason == RtFrameBlockReason.DYNAMIC_HANDOFF) dynamicHandoffSkips++;
            if (preparedRequest != null && submitTicket == null) {
                discardPreparedPublicationOrFail();
                preparedRequest = null;
                if (blockReason == RtFrameBlockReason.SEMANTIC) {
                    preparedRequestsCancelledForSemanticBlock++;
                } else {
                    preparedRequestsCancelledForReadinessBlock++;
                }
            }
            invalidateTemporalHistory();
            lastOwnedEnvironmentLevelEpoch = 0L;
            lastOwnedEnvironmentRevision = 0L;
        }
        boolean owned = false;
        if (!gateFailed && !blocked
                && acceptedSceneRevision >= 0L && width > 0 && height > 0) {
            boolean newEnvironment = !identifiesEnvironment
                    || environmentLevelEpoch != lastOwnedEnvironmentLevelEpoch
                    || environmentRevision != lastOwnedEnvironmentRevision;
            if (identifiesEnvironment && lastOwnedEnvironmentLevelEpoch != 0L
                    && (environmentLevelEpoch < lastOwnedEnvironmentLevelEpoch
                    || environmentLevelEpoch == lastOwnedEnvironmentLevelEpoch
                    && environmentRevision < lastOwnedEnvironmentRevision)) {
                fail(RtLifecycleFailureCode.SUBMISSION_ORDER_REJECTED,
                        new IllegalStateException("dynamic environment handoff regressed"));
            } else if (newEnvironment && prepareRequest(
                     width, height, camera, environment, lightmap, fog,
                     acceptedSceneRevision, acceptedSceneResetCount,
                     primitiveBatch, primitivePublicationId, depthProjection
             )) {
                if (identifiesEnvironment) {
                    lastOwnedEnvironmentLevelEpoch = environmentLevelEpoch;
                    lastOwnedEnvironmentRevision = environmentRevision;
                }
                owned = true;
            } else if (!newEnvironment) {
                owned = true;
            }
            admitPrepared();
        }
        if (!gateFailed && ledger.size() != 0 && pollTicket == null) admitPoll();
        publishHud(acceptedSceneRevision, blocked);
        return owned && !gateFailed;
    }

    synchronized void observeDynamicHandoff(
            long stagedLevelEpoch,
            long stagedRevision,
            long acceptedLevelEpoch,
            long acceptedRevision,
            RtFrameHandoffBuffer.Snapshot handoff
    ) {
        latestStagedEnvironmentLevelEpoch = stagedLevelEpoch;
        latestStagedEnvironmentRevision = stagedRevision;
        acceptedDynamicEnvironmentLevelEpoch = acceptedLevelEpoch;
        acceptedDynamicEnvironmentRevision = acceptedRevision;
        dynamicEnvironmentRevisionLag = stagedLevelEpoch == acceptedLevelEpoch
                && stagedRevision >= acceptedRevision && acceptedRevision > 0L
                ? stagedRevision - acceptedRevision : 0L;
        handoffBufferedFrames = handoff.size();
        maximumHandoffBufferedFrames = handoff.maximumSize();
        handoffFrameHits = handoff.hits();
        handoffFrameMisses = handoff.misses();
        handoffFrameEvictions = handoff.evictions();
    }

    public synchronized RtFrameGateSnapshot snapshot() {
        return new RtFrameGateSnapshot(
                nextFrameSequence, capturesStaged, capturesCommitted, capturesAborted,
                projectionBlockedFrames, lastProjectionBlocker,
                requestsBuilt, submissionsAdmitted, framesScheduled,
                providerDeferred, admissionBackpressure, ledgerBackpressure,
                semanticBlockedSkips, preparedRequestsCancelledForSemanticBlock,
                replacementWarmupSkips, dynamicHandoffSkips,
                preparedRequestsCancelledForReadinessBlock, pollCommands,
                pollNotReady, completedLeases, leasesClosed, leasesTransferred, supersededFrames,
                shutdownTransferredScheduledFrames, shutdownTransferredCommands,
                ledger.size(), maximumScheduledDebt, preparedRequest != null, submitTicket != null,
                pollTicket != null, lastScheduledSequence, lastScheduledSceneRevision,
                lastCompletedSequence, lastRenderedSceneRevision, lastResourceId,
                latestStagedEnvironmentLevelEpoch, latestStagedEnvironmentRevision,
                acceptedDynamicEnvironmentLevelEpoch, acceptedDynamicEnvironmentRevision,
                dynamicEnvironmentRevisionLag, handoffBufferedFrames,
                maximumHandoffBufferedFrames, handoffFrameHits,
                handoffFrameMisses, handoffFrameEvictions,
                lastOwnedEnvironmentLevelEpoch, lastOwnedEnvironmentRevision,
                submitLatency.p95UpperBound(), submitLatency.maximum(),
                submitLatency.secondMaximum(), pollLatency.p95UpperBound(),
                pollLatency.maximum(), pollLatency.secondMaximum(),
                lastFailureCode, lastFailureType, lastFailureMessage, closed, gateFailed
        );
    }

    synchronized boolean hasScheduledFrame() {
        return framesScheduled != 0L;
    }

    /**
     * Advances Provider completion and lease polling without admitting a new frame.
     *
     * <p>G5 uses the coordinator as a backend-only completion owner. Keeping this maintenance
     * path separate from {@link #capture} prevents a stale camera publication from manufacturing
     * duplicate frame requests while a Vulkan lease is still outstanding.</p>
     */
    public synchronized void maintenance() {
        if (closed || gateFailed) return;
        completeSubmit();
        completePoll();
        if (ledger.size() != 0 && pollTicket == null) admitPoll();
    }

    public synchronized boolean hasPendingWork() {
        return preparedRequest != null || submitTicket != null || pollTicket != null || ledger.size() != 0;
    }

    public synchronized boolean hasFailed() {
        return gateFailed;
    }

    synchronized long completedLeaseCount() {
        return completedLeases;
    }

    synchronized boolean ownsDynamicEnvironment(long levelEpoch, long revision) {
        return levelEpoch > 0L && revision > 0L
                && lastOwnedEnvironmentLevelEpoch == levelEpoch
                && lastOwnedEnvironmentRevision == revision;
    }

    public synchronized void recordExternalFailure(Throwable failure) {
        if (!closed && !gateFailed) fail(RtLifecycleFailureCode.COMMAND_FAILED,
                Objects.requireNonNull(failure, "failure"));
    }

    synchronized void recordCaptureStaged() {
        capturesStaged = incrementMetric(capturesStaged);
    }

    synchronized void recordCaptureCommitted() {
        capturesCommitted = incrementMetric(capturesCommitted);
    }

    synchronized void recordCaptureAborted() {
        capturesAborted = incrementMetric(capturesAborted);
    }

    /**
     * Records a frame-local projection contract blocker without poisoning the long-lived G9 gate.
     *
     * <p>A portal or nausea warp is a valid vanilla state, but it is not representable by the
     * public perspective-camera contract. The correct outcome is to reject only this staged
     * frame and let the next ordinary frame retry; treating that expected boundary as a command
     * failure would permanently disable RT after a transient vanilla effect.</p>
     */
    synchronized void recordProjectionBlocked(String blocker) {
        projectionBlockedFrames = incrementMetric(projectionBlockedFrames);
        lastProjectionBlocker = boundedDiagnostic(blocker, "unknown");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        long deadline = System.nanoTime() + CLOSE_POLL_TIMEOUT_NANOS;
        while (submitTicket != null && System.nanoTime() < deadline) {
            final boolean done;
            try {
                done = submitTicket.isDone();
            } catch (Throwable failure) {
                submitTicket = null;
                shutdownTransferredCommands++;
                fail(RtLifecycleFailureCode.COMMAND_FAILED, failure);
                break;
            }
            if (done) {
                completeSubmit();
                break;
            }
            LockSupport.parkNanos(100_000L);
        }
        if (submitTicket != null) {
            submitTicket = null;
            shutdownTransferredCommands++;
            fail(RtLifecycleFailureCode.CLOSE_TIMEOUT,
                    new IllegalStateException("frame submit did not return during G9 close"));
        }
        while (pollTicket != null && System.nanoTime() < deadline) {
            final boolean done;
            try {
                done = pollTicket.isDone();
            } catch (Throwable failure) {
                pollTicket = null;
                shutdownTransferredCommands++;
                fail(RtLifecycleFailureCode.COMMAND_FAILED, failure);
                break;
            }
            if (done) break;
            LockSupport.parkNanos(100_000L);
        }
        completePoll();
        if (pollTicket != null) {
            pollTicket = null;
            shutdownTransferredCommands++;
            fail(RtLifecycleFailureCode.CLOSE_TIMEOUT,
                    new IllegalStateException("completed-frame poll did not return during G9 close"));
        }
        discardPreparedPublicationOrFail();
        preparedRequest = null;
        shutdownTransferredScheduledFrames += ledger.size();
        ledger.clear();
    }

    private boolean prepareRequest(
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            long acceptedSceneRevision,
            long acceptedSceneResetCount,
            FramePrimitiveBatch primitiveBatch,
            long primitivePublicationId,
            DepthProjectionState depthProjection
    ) {
        if (preparedRequest != null || submitTicket != null) return false;
        if (!ledger.hasCapacity()) {
            ledgerBackpressure++;
            return false;
        }
        Objects.requireNonNull(camera, "camera");
        RenderFrameRequest.Builder builder = RenderFrameRequest.builder(
                        nextFrameSequence, width, height, camera)
                .minimumSceneRevision(acceptedSceneRevision)
                .environment(Objects.requireNonNull(environment, "environment"))
                .lightmap(Objects.requireNonNull(lightmap, "lightmap"))
                .fog(Objects.requireNonNull(fog, "fog"))
                .depthProjection(Objects.requireNonNull(depthProjection, "depthProjection"))
                .primitiveBatch(Objects.requireNonNull(primitiveBatch, "primitiveBatch"));
        if (primitivePublicationId < 0L
                || !primitiveBatch.isEmpty() && primitivePublicationId == 0L) {
            throw new IllegalArgumentException("frame primitive publication identity is invalid");
        }
        if (previousCamera == null || cameraCut(previousCamera, camera)) {
            builder.resetTemporalHistory(HistoryResetReason.CAMERA_CUT);
        }
        if (previousWidth != 0 && (previousWidth != width || previousHeight != height)) {
            builder.resetTemporalHistory(HistoryResetReason.EXPLICIT_RESET);
        }
        if (previousSceneResetCount >= 0L && previousSceneResetCount != acceptedSceneResetCount) {
            builder.resetTemporalHistory(HistoryResetReason.SCENE_DISCONTINUITY);
        }
        preparedRequest = builder.build();
        preparedPrimitivePublicationId = primitivePublicationId;
        previousCamera = camera;
        previousWidth = width;
        previousHeight = height;
        previousSceneResetCount = acceptedSceneResetCount;
        requestsBuilt++;
        return true;
    }

    private void invalidateTemporalHistory() {
        previousCamera = null;
        previousWidth = 0;
        previousHeight = 0;
        previousSceneResetCount = -1L;
    }

    private void admitPrepared() {
        if (preparedRequest == null || submitTicket != null) return;
        RtFrameGateway.Ticket<RayTracingRenderer.FrameSubmissionAttempt> ticket;
        try {
            ticket = Objects.requireNonNull(gateway.submit(preparedRequest), "frame submit ticket");
        } catch (Throwable failure) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED, failure);
            return;
        }
        if (!ticket.accepted()) {
            RtLifecycleFailureCode rejection = ticket.rejection();
            if (rejection == RtLifecycleFailureCode.NOT_READY
                    || rejection == RtLifecycleFailureCode.COMMAND_QUEUE_FULL) {
                admissionBackpressure++;
                return;
            }
            fail(rejection, new IllegalStateException("frame submission admission rejected"));
            return;
        }
        submitTicket = ticket;
        submitAdmittedNanos = System.nanoTime();
        submissionsAdmitted++;
    }

    private void completeSubmit() {
        if (submitTicket == null) return;
        try {
            if (!submitTicket.isDone()) return;
        } catch (Throwable failure) {
            submitTicket = null;
            fail(RtLifecycleFailureCode.COMMAND_FAILED, failure);
            return;
        }
        RtFrameGateway.Ticket<RayTracingRenderer.FrameSubmissionAttempt> completed = submitTicket;
        submitTicket = null;
        submitLatency.record(System.nanoTime() - submitAdmittedNanos);
        submitAdmittedNanos = 0L;
        final Throwable failure;
        final RayTracingRenderer.FrameSubmissionAttempt attempt;
        try {
            failure = completed.failureNow();
            attempt = completed.resultNow();
        } catch (Throwable pollingFailure) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED, pollingFailure);
            return;
        }
        if (failure != null) {
            RtLifecycleFailureCode code;
            try {
                code = completed.completionFailureCode();
            } catch (Throwable classificationFailure) {
                code = RtLifecycleFailureCode.COMMAND_FAILED;
                failure.addSuppressed(classificationFailure);
            }
            fail(code, failure);
            return;
        }
        if (attempt instanceof RayTracingRenderer.FrameSubmissionDeferred) {
            providerDeferred++;
            return;
        }
        if (!(attempt instanceof RayTracingRenderer.FrameSubmitted submitted)
                || preparedRequest == null) {
            fail(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    new IllegalStateException("frame completion omitted admission evidence"));
            return;
        }
        RayTracingRenderer.FrameSubmissionResult result = submitted.submission();
        if (result.frameSequence() != preparedRequest.sequence()
                || result.scheduledSceneRevision() < preparedRequest.minimumSceneRevision()) {
            fail(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    new IllegalStateException("scheduled frame does not satisfy retained request"));
            return;
        }
        try {
            ledger.add(result.frameSequence(), preparedRequest.minimumSceneRevision(),
                    result.scheduledSceneRevision());
        } catch (Throwable ledgerFailure) {
            fail(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION, ledgerFailure);
            return;
        }
        long submittedPublicationId = preparedPrimitivePublicationId;
        preparedPrimitivePublicationId = 0L;
        maximumScheduledDebt = Math.max(maximumScheduledDebt, ledger.size());
        lastScheduledSequence = result.frameSequence();
        lastScheduledSceneRevision = result.scheduledSceneRevision();
        framesScheduled++;
        preparedRequest = null;
        boolean sequenceExhausted = nextFrameSequence == Long.MAX_VALUE;
        if (!sequenceExhausted) nextFrameSequence++;
        if (submittedPublicationId != 0L) {
            try {
                primitiveCommitSink.submitted(submittedPublicationId);
            } catch (Throwable commitFailure) {
                fail(RtLifecycleFailureCode.COMMAND_FAILED, commitFailure);
                return;
            }
        }
        if (sequenceExhausted) {
            fail(RtLifecycleFailureCode.SUBMISSION_ORDER_REJECTED,
                    new IllegalStateException("frame sequence space exhausted"));
        }
    }

    private void admitPoll() {
        RtFrameGateway.Ticket<VulkanFrameInterop.FramePollResult> ticket;
        try {
            ticket = Objects.requireNonNull(gateway.pollCompleted(), "frame poll ticket");
        } catch (Throwable failure) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED, failure);
            return;
        }
        if (!ticket.accepted()) {
            RtLifecycleFailureCode rejection = ticket.rejection();
            if (rejection == RtLifecycleFailureCode.NOT_READY
                    || rejection == RtLifecycleFailureCode.COMMAND_QUEUE_FULL) {
                admissionBackpressure++;
                return;
            }
            fail(rejection, new IllegalStateException("frame poll admission rejected"));
            return;
        }
        pollTicket = ticket;
        pollAdmittedNanos = System.nanoTime();
        pollCommands++;
    }

    private void completePoll() {
        if (pollTicket == null) return;
        try {
            if (!pollTicket.isDone()) return;
        } catch (Throwable failure) {
            pollTicket = null;
            fail(RtLifecycleFailureCode.COMMAND_FAILED, failure);
            return;
        }
        RtFrameGateway.Ticket<VulkanFrameInterop.FramePollResult> completed = pollTicket;
        pollTicket = null;
        pollLatency.record(System.nanoTime() - pollAdmittedNanos);
        pollAdmittedNanos = 0L;
        final Throwable failure;
        final VulkanFrameInterop.FramePollResult result;
        try {
            failure = completed.failureNow();
            result = completed.resultNow();
        } catch (Throwable pollingFailure) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED, pollingFailure);
            return;
        }
        if (failure != null) {
            RtLifecycleFailureCode code;
            try {
                code = completed.completionFailureCode();
            } catch (Throwable classificationFailure) {
                code = RtLifecycleFailureCode.COMMAND_FAILED;
                failure.addSuppressed(classificationFailure);
            }
            fail(code, failure);
            return;
        }
        if (result == VulkanFrameInterop.FrameNotReady.INSTANCE) {
            pollNotReady++;
            return;
        }
        if (!(result instanceof VulkanFrameInterop.FrameAvailable available)) {
            fail(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    new IllegalStateException("frame poll returned unknown evidence"));
            return;
        }
        validateAndTransfer(available.lease());
    }

    private void validateAndTransfer(GpuFrameLease lease) {
        boolean transferred = false;
        try {
            GpuFrameLease.FrameDescriptor descriptor = Objects.requireNonNull(
                    lease.descriptor(), "GPU frame descriptor");
            RtFrameAdmissionLedger.Match match = ledger.match(descriptor.frameSequence());
            if (lease.state() != GpuFrameLease.LeaseState.ACTIVE || match == null
                    || descriptor.renderedSceneRevision() < match.minimumRevision()
                    || descriptor.renderedSceneRevision() != match.scheduledRevision()) {
                fail(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                        new IllegalStateException("completed lease violates scheduled frame causality"));
                return;
            }
            int retired = ledger.retireThrough(descriptor.frameSequence());
            supersededFrames += retired - 1L;
            completedLeases++;
            lastCompletedSequence = descriptor.frameSequence();
            lastRenderedSceneRevision = descriptor.renderedSceneRevision();
            lastResourceId = descriptor.resourceId();
            transferred = leaseSink.accept(lease);
            if (transferred) leasesTransferred++;
        } catch (Throwable failure) {
            fail(RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION, failure);
        } finally {
            if (transferred) return;
            try {
                lease.close();
                leasesClosed++;
            } catch (Throwable closeFailure) {
                fail(RtLifecycleFailureCode.COMMAND_FAILED, closeFailure);
            }
        }
    }

    private void publishHud(long acceptedSceneRevision, boolean semanticBlocked) {
        RtSceneTakeoverState state;
        if (gateFailed) state = RtSceneTakeoverState.FAILED;
        else if (semanticBlocked) state = RtSceneTakeoverState.BLOCKED;
        else if (framesScheduled != 0L) state = RtSceneTakeoverState.FRAME_SCHEDULED;
        else if (acceptedSceneRevision >= 0L) state = RtSceneTakeoverState.SCENE_ACCEPTED;
        else state = RtSceneTakeoverState.HOST_ONLY;
        RtTakeoverHud.publishFrame(state);
    }

    private void fail(RtLifecycleFailureCode code, Throwable failure) {
        Throwable discardFailure = discardPreparedPublication();
        if (discardFailure != null) {
            if (failure == null) failure = discardFailure;
            else failure.addSuppressed(discardFailure);
        }
        if (submitTicket == null) preparedRequest = null;
        RtLifecycleFailureCode normalizedCode = code == null || code == RtLifecycleFailureCode.NONE
                ? RtLifecycleFailureCode.COMMAND_FAILED : code;
        if (gateFailed) {
            LOGGER.error("{} secondary failure: code={}", RtFrameReporter.RUNTIME_MARKER,
                    normalizedCode, failure);
            return;
        }
        gateFailed = true;
        lastFailureCode = normalizedCode;
        lastFailureType = failure == null ? "unknown" : failure.getClass().getName();
        lastFailureMessage = boundedFailureMessage(failure);
        LOGGER.error("{} failed: code={}", RtFrameReporter.RUNTIME_MARKER,
                normalizedCode, failure);
    }

    private void discardPreparedPublicationOrFail() {
        Throwable failure = discardPreparedPublication();
        if (failure != null) fail(RtLifecycleFailureCode.COMMAND_FAILED, failure);
    }

    private Throwable discardPreparedPublication() {
        if (preparedPrimitivePublicationId == 0L) return null;
        long publicationId = preparedPrimitivePublicationId;
        preparedPrimitivePublicationId = 0L;
        try {
            primitiveCommitSink.discarded(publicationId);
            return null;
        } catch (Throwable failure) {
            return failure;
        }
    }

    private static String boundedFailureMessage(Throwable failure) {
        if (failure == null || failure.getMessage() == null || failure.getMessage().isBlank()) {
            return "none";
        }
        String message = failure.getMessage().replace('\n', ' ').replace('\r', ' ');
        return message.length() <= 160 ? message : message.substring(0, 160);
    }

    private static String boundedDiagnostic(String value, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        String normalized = value.replace('\n', ' ').replace('\r', ' ');
        return normalized.length() <= 96 ? normalized : normalized.substring(0, 96);
    }

    private static boolean cameraCut(CameraState previous, CameraState current) {
        double dx = current.x() - previous.x();
        double dy = current.y() - previous.y();
        double dz = current.z() - previous.z();
        float directionDot = previous.forwardX() * current.forwardX()
                + previous.forwardY() * current.forwardY()
                + previous.forwardZ() * current.forwardZ();
        return dx * dx + dy * dy + dz * dz > 256.0D || directionDot < 0.5F;
    }

    private static long incrementMetric(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }
}
