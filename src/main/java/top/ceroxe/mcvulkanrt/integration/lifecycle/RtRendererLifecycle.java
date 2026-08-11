package top.ceroxe.mcvulkanrt.integration.lifecycle;

import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RayTracingRendererConfig;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.RendererDiagnostics;
import top.ceroxe.rt.renderer.api.RendererBootstrap;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Sole integration owner for one RTRenderer epoch.
 *
 * <p>This public boundary owns lifecycle state and immutable evidence. Queue execution and the
 * renderer reference are confined to {@link RtSubmissionLane}, so later Minecraft integration
 * cannot bypass single-writer admission or reach Provider internals.</p>
 */
public final class RtRendererLifecycle implements AutoCloseable {
    private static final long PROVIDER_DIAGNOSTICS_INTERVAL_NANOS = 5_000_000_000L;
    public static final int DEFAULT_COMMAND_CAPACITY = 1 << 10;
    public static final Duration DEFAULT_CLOSE_TIMEOUT = Duration.ofSeconds(15);

    private static final AtomicLong NEXT_RENDERER_EPOCH = new AtomicLong(1L);

    private final Object admissionLock = new Object();
    private final long rendererEpoch;
    private final RtLifecycleRecorder recorder;
    private final RtLifecycleReporter reporter;
    private final RtSubmissionLane submissionLane;
    private final RtCompletion<RtLifecycleSnapshot> startCompletion = new RtCompletion<>();
    private final RtCompletion<RtLifecycleSnapshot> closeCompletion = new RtCompletion<>();
    private final AtomicLong acceptedCommands = new AtomicLong();
    private final AtomicLong completedCommands = new AtomicLong();
    private final AtomicLong deferredFrames = new AtomicLong();
    private final AtomicLong rejectedCommands = new AtomicLong();
    private final AtomicLong failedCommands = new AtomicLong();
    private final AtomicLong maxQueueDepth = new AtomicLong();

    private volatile RtLifecycleState state = RtLifecycleState.NEW;
    private volatile RtProviderStatus providerStatus = RtProviderStatus.UNKNOWN;
    private volatile RtLifecycleFailureDetail activeFailure = RtLifecycleFailureDetail.none();
    private volatile int outstandingGpuFrameLeases;
    private volatile boolean nativeCleanupPending;
    private volatile boolean deviceRecoveryPending;
    private volatile boolean vulkanInteropAvailable;
    private volatile boolean closeRequested;
    private volatile boolean workerAlive;
    private volatile boolean cleanupComplete;
    private volatile boolean openFailureCleanupComplete = true;
    private volatile int inFlight;
    private volatile RendererDiagnostics latestDiagnostics;
    /** Submission-lane confined timestamp; checked before asking the Provider to build a snapshot. */
    private long lastDiagnosticsSampleNanos;

    public static RtRendererLifecycle production() {
        RayTracingRendererConfig config = RayTracingRendererConfig.expertBuilder()
                .validationEnabled(Boolean.getBoolean("mcvulkanrt.renderer.validation"))
                .gpuTimingsEnabled(true)
                // G1 must not accidentally establish a CPU readback presentation path.
                .cpuFrameReadbackEnabled(false)
                .build();
        return production(config, DEFAULT_COMMAND_CAPACITY, RtLifecycleTrace.DEFAULT_CAPACITY);
    }

    public static RtRendererLifecycle production(
            RayTracingRendererConfig config,
            int commandCapacity,
            int traceCapacity
    ) {
        return new RtRendererLifecycle(
                RendererBootstrap::openExpert,
                config,
                commandCapacity,
                new RtLifecycleTrace(traceCapacity),
                true
        );
    }

    RtRendererLifecycle(
            RtProviderSession.RendererFactory rendererFactory,
            RayTracingRendererConfig rendererConfig,
            int commandCapacity,
            RtLifecycleTrace trace,
            boolean requireVulkanInterop
    ) {
        this(rendererFactory, rendererConfig, commandCapacity, trace, requireVulkanInterop,
                new RtLifecycleReporter());
    }

    RtRendererLifecycle(
            RtProviderSession.RendererFactory rendererFactory,
            RayTracingRendererConfig rendererConfig,
            int commandCapacity,
            RtLifecycleTrace trace,
            boolean requireVulkanInterop,
            RtLifecycleReporter reporter
    ) {
        if (commandCapacity < 2) {
            throw new IllegalArgumentException("command capacity must be >= 2");
        }
        rendererEpoch = nextRendererEpoch();
        recorder = new RtLifecycleRecorder(rendererEpoch, Objects.requireNonNull(trace, "trace"));
        this.reporter = Objects.requireNonNull(reporter, "reporter");
        submissionLane = new RtSubmissionLane(
                this,
                Objects.requireNonNull(rendererFactory, "rendererFactory"),
                Objects.requireNonNull(rendererConfig, "rendererConfig").copyBuilder()
                        .cpuFrameReadbackEnabled(false)
                        .build(),
                commandCapacity,
                requireVulkanInterop
        );
    }

    /** Starts Provider discovery without blocking the Minecraft client thread. */
    public RtCompletion<RtLifecycleSnapshot> startAsync() {
        synchronized (admissionLock) {
            if (state != RtLifecycleState.NEW) return startCompletion;
            state = RtLifecycleState.STARTING;
            recorder.startRequested();
            try {
                submissionLane.start(Thread.currentThread().getContextClassLoader());
            } catch (Throwable failure) {
                workerAlive = false;
                providerOpenFailed(RtLifecycleFailureCode.OPEN_FAILED, failure, 0L);
            }
        }
        return startCompletion;
    }

    /** Enqueues one immutable scene transaction and never waits for Provider or GPU work. */
    public RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> apply(SceneTransaction transaction) {
        Objects.requireNonNull(transaction, "transaction");
        return submissionLane.enqueue(
                RtSubmissionCommand.Kind.APPLY,
                transaction,
                transaction.revision()
        );
    }

    /** Enqueues one immutable capacity-aware frame request without blocking the caller. */
    public RtCommandAdmission<RayTracingRenderer.FrameSubmissionAttempt> trySubmit(
            RenderFrameRequest request
    ) {
        Objects.requireNonNull(request, "request");
        return submissionLane.enqueue(
                RtSubmissionCommand.Kind.FRAME,
                request,
                request.sequence()
        );
    }

    /** Enqueues one non-blocking completed-frame poll on the renderer's owning thread. */
    public RtCommandAdmission<VulkanFrameInterop.FramePollResult> pollLatestGpuFrame() {
        return submissionLane.enqueue(
                RtSubmissionCommand.Kind.POLL_FRAME,
                RtFramePollMarker.INSTANCE,
                -1L
        );
    }

    private enum RtFramePollMarker {
        INSTANCE
    }

    /** Stops admission and drains every command accepted before this call. */
    public RtCompletion<RtLifecycleSnapshot> closeAsync() {
        boolean signalWorker = false;
        boolean completeWithoutWorker = false;
        synchronized (admissionLock) {
            if (state == RtLifecycleState.CLOSED) return closeCompletion;
            if (state == RtLifecycleState.NEW) {
                closeRequested = true;
                state = RtLifecycleState.CLOSED;
                providerStatus = RtProviderStatus.CLOSED;
                cleanupComplete = true;
                recorder.closeRequested(0, 0);
                recorder.closeCompleted(true, RtLifecycleFailureCode.NONE, 0, 0, 0L);
                RtLifecycleSnapshot closed = snapshot();
                reporter.report(closed);
                startCompletion.succeed(closed);
                closeCompletion.succeed(closed);
                return closeCompletion;
            }
            if (state != RtLifecycleState.CLOSING) {
                closeRequested = true;
                state = RtLifecycleState.CLOSING;
                recorder.closeRequested(submissionLane.queueDepth(), inFlight);
                signalWorker = workerAlive;
                completeWithoutWorker = !workerAlive;
            }
        }
        if (signalWorker) {
            submissionLane.signalClose();
        } else if (completeWithoutWorker) {
            providerAbsentAtClose();
            closeCompleted(RtLifecycleFailureCode.NONE, null, true, 0L);
        }
        return closeCompletion;
    }

    public boolean closeAndAwait(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("close timeout must not be negative");
        }
        long started = System.nanoTime();
        try {
            RtLifecycleSnapshot closed = closeAsync().await(timeout);
            Duration remaining = remainingTimeout(timeout, System.nanoTime() - started);
            if (!submissionLane.awaitTermination(remaining)) {
                recordExternalFailure(
                        RtLifecycleFailureCode.CLOSE_TIMEOUT,
                        new TimeoutException("renderer submission worker did not terminate")
                );
                return false;
            }
            return closed.cleanupComplete();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            recordExternalFailure(RtLifecycleFailureCode.CLOSE_INTERRUPTED, interrupted);
            return false;
        } catch (TimeoutException timeoutFailure) {
            recordExternalFailure(RtLifecycleFailureCode.CLOSE_TIMEOUT, timeoutFailure);
            return false;
        } catch (RtLifecycleException closeFailure) {
            recordExternalFailure(RtLifecycleFailureCode.CLOSE_FAILED, closeFailure);
            return false;
        }
    }

    @Override
    public void close() {
        if (!closeAndAwait(DEFAULT_CLOSE_TIMEOUT)) {
            throw new IllegalStateException("renderer lifecycle did not close cleanly: " + snapshot());
        }
    }

    public RtLifecycleSnapshot snapshot() {
        return new RtLifecycleSnapshot(
                rendererEpoch,
                state,
                providerStatus,
                activeFailure,
                submissionLane.queueDepth(),
                submissionLane.queueCapacity(),
                inFlight,
                acceptedCommands.get(),
                completedCommands.get(),
                deferredFrames.get(),
                rejectedCommands.get(),
                failedCommands.get(),
                maxQueueDepth.get(),
                outstandingGpuFrameLeases,
                nativeCleanupPending,
                deviceRecoveryPending,
                vulkanInteropAvailable,
                workerAlive,
                cleanupComplete,
                recorder.overwrittenCount(),
                recorder.droppedCount()
        );
    }

    public RtLifecycleTrace.Snapshot traceSnapshot() {
        return recorder.snapshot();
    }

    long rendererEpoch() {
        return rendererEpoch;
    }

    void workerStarted() {
        workerAlive = true;
    }

    boolean closeRequested() {
        return closeRequested;
    }

    int inFlight() {
        return inFlight;
    }

    <T> RtCommandAdmission<T> admit(
            ArrayBlockingQueue<RtSubmissionCommand<?>> commands,
            RtSubmissionCommand.Kind kind,
            Object payload,
            long subjectRevision
    ) {
        int depth;
        RtCompletion<T> completion;
        RtSubmissionCommand<T> command;
        synchronized (admissionLock) {
            RtLifecycleFailureCode rejection = rejectionForState(state);
            if (rejection != RtLifecycleFailureCode.NONE) {
                return reject(kind, subjectRevision, rejection, commands.size());
            }
            if (commands.remainingCapacity() == 0) {
                return reject(
                        kind,
                        subjectRevision,
                        RtLifecycleFailureCode.COMMAND_QUEUE_FULL,
                        commands.size()
                );
            }
            completion = new RtCompletion<>();
            command = new RtSubmissionCommand<>(
                    kind, payload, subjectRevision, completion
            );
            if (!commands.offer(command)) {
                // The admission lock makes this impossible unless the queue implementation violates
                // its capacity contract; keep the rejection fail-closed if that ever occurs.
                return reject(
                        kind,
                        subjectRevision,
                        RtLifecycleFailureCode.COMMAND_QUEUE_FULL,
                        commands.size()
                );
            }
            acceptedCommands.incrementAndGet();
            depth = commands.size();
            maxQueueDepth.accumulateAndGet(depth, Math::max);
        }
        recorder.commandQueued(command, depth, inFlight);
        return RtCommandAdmission.accepted(completion);
    }

    private <T> RtCommandAdmission<T> reject(
            RtSubmissionCommand.Kind kind,
            long subjectRevision,
            RtLifecycleFailureCode failureCode,
            int queueDepth
    ) {
        long rejectionCount = rejectedCommands.incrementAndGet();
        // The exact counter is authoritative. Trace the initial burst and logarithmic milestones
        // so a retry storm remains observable without overwriting the causal command evidence.
        if (rejectionCount <= 16L || (rejectionCount & (rejectionCount - 1L)) == 0L) {
            recorder.commandRejected(kind, subjectRevision, failureCode, queueDepth, inFlight);
        }
        return RtCommandAdmission.rejected(failureCode);
    }

    void providerOpened(
            RtProviderSession.ProviderEvidence evidence,
            boolean interopAvailable,
            long durationNanos
    ) {
        applyProviderEvidence(evidence);
        vulkanInteropAvailable = interopAvailable;
        synchronized (admissionLock) {
            state = closeRequested ? RtLifecycleState.CLOSING : RtLifecycleState.READY;
        }
        recorder.openCompleted(
                true,
                RtLifecycleFailureCode.NONE,
                submissionLane.queueDepth(),
                durationNanos,
                interopAvailable
        );
        RtLifecycleSnapshot opened = snapshot();
        reporter.report(opened);
        startCompletion.succeed(opened);
    }

    void providerOpenFailed(
            RtLifecycleFailureCode code,
            Throwable failure,
            long durationNanos
    ) {
        activeFailure = RtLifecycleFailureDetail.from(code, failure);
        openFailureCleanupComplete = code != RtLifecycleFailureCode.OPEN_FAILURE_CLEANUP_FAILED;
        providerStatus = RtProviderStatus.CLOSED;
        synchronized (admissionLock) {
            if (!closeRequested) state = RtLifecycleState.FAILED;
        }
        recorder.openCompleted(false, code, submissionLane.queueDepth(), durationNanos, false);
        RtLifecycleSnapshot failed = snapshot();
        reporter.report(failed);
        startCompletion.succeed(failed);
    }

    void commandStarted() {
        inFlight = 1;
    }

    void frameDeferred() {
        deferredFrames.incrementAndGet();
    }

    void commandSucceeded() {
        completedCommands.incrementAndGet();
    }

    void commandFailed() {
        failedCommands.incrementAndGet();
    }

    void commandFinished(
            RtSubmissionCommand<?> command,
            long resultRevision,
            RtLifecycleTrace.ResultCode resultCode,
            RtLifecycleFailureCode failureCode,
            int queueDepth
    ) {
        inFlight = 0;
        recorder.commandCompleted(command, resultRevision, resultCode, failureCode, queueDepth, 0);
    }

    void failUnprocessed(RtSubmissionCommand<?> command, RtLifecycleFailureCode code) {
        failedCommands.incrementAndGet();
        recorder.commandCompleted(
                command,
                RtLifecycleRecorder.NO_REVISION,
                RtLifecycleTrace.ResultCode.FAILED,
                code,
                submissionLane.queueDepth(),
                0
        );
        command.failUnstarted(new RtLifecycleException(code, "renderer submission lane is frozen"));
    }

    boolean refreshProviderEvidence(RtProviderSession session) {
        try {
            RtProviderSession.ProviderEvidence evidence = session.observe();
            applyProviderEvidence(evidence);
            if (!evidence.consistent()) {
                markTerminalFailure(
                        RtLifecycleFailureCode.PROVIDER_HEALTH_MISMATCH,
                        new IllegalStateException("provider status and health disagree")
                );
                return false;
            }
            if (evidence.status() != RtProviderStatus.READY) {
                markTerminalFailure(
                        RtLifecycleFailureCode.PROVIDER_TERMINAL_FAILURE,
                        new IllegalStateException("provider no longer accepts submissions")
                );
                return false;
            }
            return true;
        } catch (Throwable observationFailure) {
            markTerminalFailure(
                    RtLifecycleFailureCode.PROVIDER_OBSERVATION_FAILED,
                    observationFailure
            );
            return false;
        }
    }

    void applyProviderEvidence(RtProviderSession.ProviderEvidence evidence) {
        providerStatus = evidence.status();
        outstandingGpuFrameLeases = evidence.outstandingGpuFrameLeases();
        nativeCleanupPending = evidence.nativeCleanupPending();
        deviceRecoveryPending = evidence.deviceRecoveryPending();
    }

    boolean shouldSampleProviderDiagnostics() {
        long now = System.nanoTime();
        if (lastDiagnosticsSampleNanos != 0L
                && now - lastDiagnosticsSampleNanos < PROVIDER_DIAGNOSTICS_INTERVAL_NANOS) {
            return false;
        }
        lastDiagnosticsSampleNanos = now;
        return true;
    }

    void recordProviderDiagnostics(RendererDiagnostics diagnostics) {
        latestDiagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        RtProviderDiagnosticsReporter.report(rendererEpoch, diagnostics);
    }

    public RendererDiagnostics latestDiagnostics() {
        return latestDiagnostics;
    }

    void markTerminalFailure(RtLifecycleFailureCode code, Throwable failure) {
        activeFailure = RtLifecycleFailureDetail.from(code, failure);
        synchronized (admissionLock) {
            if (!closeRequested) state = RtLifecycleState.FAILED;
        }
        recorder.providerTerminal(code, submissionLane.queueDepth(), inFlight);
        reporter.report(snapshot());
    }

    void providerAbsentAtClose() {
        providerStatus = RtProviderStatus.CLOSED;
        outstandingGpuFrameLeases = 0;
        nativeCleanupPending = false;
        deviceRecoveryPending = false;
    }

    void closeCompleted(
            RtLifecycleFailureCode failureCode,
            Throwable failure,
            boolean queueEmpty,
            long durationNanos
    ) {
        if (failureCode != RtLifecycleFailureCode.NONE) {
            activeFailure = RtLifecycleFailureDetail.from(failureCode, failure);
        }
        synchronized (admissionLock) {
            cleanupComplete = failureCode == RtLifecycleFailureCode.NONE
                    && openFailureCleanupComplete
                    && queueEmpty
                    && inFlight == 0
                    && outstandingGpuFrameLeases == 0
                    && !nativeCleanupPending
                    && !deviceRecoveryPending;
            state = RtLifecycleState.CLOSED;
            workerAlive = false;
        }
        recorder.closeCompleted(
                cleanupComplete,
                failureCode,
                submissionLane.queueDepth(),
                inFlight,
                durationNanos
        );
        RtLifecycleSnapshot closed = snapshot();
        reporter.report(closed);
        closeCompletion.succeed(closed);
    }

    private void recordExternalFailure(RtLifecycleFailureCode code, Throwable failure) {
        activeFailure = RtLifecycleFailureDetail.from(code, failure);
        recorder.externalFailure(code, submissionLane.queueDepth(), inFlight);
    }

    private static long nextRendererEpoch() {
        long epoch = NEXT_RENDERER_EPOCH.getAndIncrement();
        if (epoch <= 0L) {
            throw new IllegalStateException("renderer epoch space exhausted");
        }
        return epoch;
    }

    private static Duration remainingTimeout(Duration timeout, long elapsedNanos) {
        Duration elapsed = Duration.ofNanos(Math.max(0L, elapsedNanos));
        return timeout.compareTo(elapsed) > 0 ? timeout.minus(elapsed) : Duration.ZERO;
    }

    private static RtLifecycleFailureCode rejectionForState(RtLifecycleState state) {
        return switch (state) {
            case READY -> RtLifecycleFailureCode.NONE;
            case NEW, STARTING -> RtLifecycleFailureCode.NOT_READY;
            case FAILED -> RtLifecycleFailureCode.PROVIDER_TERMINAL_FAILURE;
            case CLOSING -> RtLifecycleFailureCode.CLOSING;
            case CLOSED -> RtLifecycleFailureCode.CLOSED;
        };
    }
}
