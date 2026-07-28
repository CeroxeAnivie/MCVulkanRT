package top.ceroxe.mcvulkanrt.integration.frame;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTakeoverState;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHud;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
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
    private final RtFrameLatencyHistogram submitLatency = new RtFrameLatencyHistogram();
    private final RtFrameLatencyHistogram pollLatency = new RtFrameLatencyHistogram();
    private RenderFrameRequest preparedRequest;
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
    private long submissionsAdmitted;
    private long framesScheduled;
    private long providerDeferred;
    private long admissionBackpressure;
    private long ledgerBackpressure;
    private long semanticBlockedSkips;
    private long preparedRequestsCancelledForSemanticBlock;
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
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.leaseSink = Objects.requireNonNull(leaseSink, "leaseSink");
        ledger = new RtFrameAdmissionLedger(ledgerCapacity);
    }

    public synchronized void capture(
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
        if (closed) return;
        completeSubmit();
        completePoll();
        if (upstreamFailed && !gateFailed) {
            fail(RtLifecycleFailureCode.COMMAND_FAILED,
                    new IllegalStateException("upstream scene gate failed"));
        }
        if (!gateFailed && semanticBlocked) {
            semanticBlockedSkips++;
            if (preparedRequest != null && submitTicket == null) {
                preparedRequest = null;
                preparedRequestsCancelledForSemanticBlock++;
            }
            invalidateTemporalHistory();
        }
        if (!gateFailed && !semanticBlocked
                && acceptedSceneRevision >= 0L && width > 0 && height > 0) {
            prepareRequest(width, height, camera, environment, lightmap, fog,
                    acceptedSceneRevision, acceptedSceneResetCount);
            admitPrepared();
        }
        if (!gateFailed && ledger.size() != 0 && pollTicket == null) admitPoll();
        publishHud(acceptedSceneRevision, semanticBlocked);
    }

    public synchronized RtFrameGateSnapshot snapshot() {
        return new RtFrameGateSnapshot(
                nextFrameSequence, capturesStaged, capturesCommitted, capturesAborted,
                requestsBuilt, submissionsAdmitted, framesScheduled,
                providerDeferred, admissionBackpressure, ledgerBackpressure,
                semanticBlockedSkips, preparedRequestsCancelledForSemanticBlock, pollCommands,
                pollNotReady, completedLeases, leasesClosed, leasesTransferred, supersededFrames,
                shutdownTransferredScheduledFrames, shutdownTransferredCommands,
                ledger.size(), maximumScheduledDebt, preparedRequest != null, submitTicket != null,
                pollTicket != null, lastScheduledSequence, lastScheduledSceneRevision,
                lastCompletedSequence, lastRenderedSceneRevision, lastResourceId,
                submitLatency.p95UpperBound(), submitLatency.maximum(),
                submitLatency.secondMaximum(), pollLatency.p95UpperBound(),
                pollLatency.maximum(), pollLatency.secondMaximum(),
                lastFailureCode, lastFailureType, lastFailureMessage, closed, gateFailed
        );
    }

    synchronized boolean hasScheduledFrame() {
        return framesScheduled != 0L;
    }

    synchronized boolean hasFailed() {
        return gateFailed;
    }

    synchronized long completedLeaseCount() {
        return completedLeases;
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
        preparedRequest = null;
        shutdownTransferredScheduledFrames += ledger.size();
        ledger.clear();
    }

    private void prepareRequest(
            int width,
            int height,
            CameraState camera,
            EnvironmentState environment,
            LightmapState lightmap,
            DistanceFogState fog,
            long acceptedSceneRevision,
            long acceptedSceneResetCount
    ) {
        if (preparedRequest != null || submitTicket != null) return;
        if (!ledger.hasCapacity()) {
            ledgerBackpressure++;
            return;
        }
        Objects.requireNonNull(camera, "camera");
        RenderFrameRequest.Builder builder = RenderFrameRequest.builder(
                        nextFrameSequence, width, height, camera)
                .minimumSceneRevision(acceptedSceneRevision)
                .environment(Objects.requireNonNull(environment, "environment"))
                .lightmap(Objects.requireNonNull(lightmap, "lightmap"))
                .fog(Objects.requireNonNull(fog, "fog"));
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
        previousCamera = camera;
        previousWidth = width;
        previousHeight = height;
        previousSceneResetCount = acceptedSceneResetCount;
        requestsBuilt++;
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
        maximumScheduledDebt = Math.max(maximumScheduledDebt, ledger.size());
        lastScheduledSequence = result.frameSequence();
        lastScheduledSceneRevision = result.scheduledSceneRevision();
        framesScheduled++;
        preparedRequest = null;
        if (nextFrameSequence == Long.MAX_VALUE) {
            fail(RtLifecycleFailureCode.SUBMISSION_ORDER_REJECTED,
                    new IllegalStateException("frame sequence space exhausted"));
        } else {
            nextFrameSequence++;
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

    private static String boundedFailureMessage(Throwable failure) {
        if (failure == null || failure.getMessage() == null || failure.getMessage().isBlank()) {
            return "none";
        }
        String message = failure.getMessage().replace('\n', ' ').replace('\r', ' ');
        return message.length() <= 160 ? message : message.substring(0, 160);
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
