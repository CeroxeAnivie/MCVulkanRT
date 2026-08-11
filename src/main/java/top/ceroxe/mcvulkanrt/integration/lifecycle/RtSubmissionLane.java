package top.ceroxe.mcvulkanrt.integration.lifecycle;

import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.RayTracingRendererConfig;
import top.ceroxe.rt.renderer.api.RenderFrameRequest;
import top.ceroxe.rt.renderer.api.RendererDeviceException;
import top.ceroxe.rt.renderer.api.RendererException;
import top.ceroxe.rt.renderer.api.RendererStateException;
import top.ceroxe.rt.renderer.api.SceneRevisionException;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.SceneValidationException;
import top.ceroxe.rt.renderer.api.SubmissionOrderException;
import top.ceroxe.rt.renderer.api.SubmissionRejectedException;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bounded execution lane for all renderer mutations and renderer close.
 *
 * <p>This class owns the worker, queue and Provider session. The lifecycle owner receives only
 * immutable public evidence and counters; the renderer reference therefore cannot escape the
 * single-writer thread.</p>
 */
final class RtSubmissionLane {
    private static final int HEALTH_SAMPLE_MASK = 0xff;
    private static final long NO_REVISION = -1L;

    private final RtRendererLifecycle owner;
    private final RtProviderSession.RendererFactory rendererFactory;
    private final RayTracingRendererConfig rendererConfig;
    private final boolean requireVulkanInterop;
    private final ArrayBlockingQueue<RtSubmissionCommand<?>> commands;
    private final Semaphore wakeups = new Semaphore(0);
    private final AtomicBoolean wakeupPending = new AtomicBoolean();
    private volatile Thread workerThread;
    private volatile CloseResult closeResult;

    RtSubmissionLane(
            RtRendererLifecycle owner,
            RtProviderSession.RendererFactory rendererFactory,
            RayTracingRendererConfig rendererConfig,
            int commandCapacity,
            boolean requireVulkanInterop
    ) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.rendererFactory = Objects.requireNonNull(rendererFactory, "rendererFactory");
        this.rendererConfig = Objects.requireNonNull(rendererConfig, "rendererConfig");
        this.requireVulkanInterop = requireVulkanInterop;
        this.commands = new ArrayBlockingQueue<>(commandCapacity);
    }

    void start(ClassLoader contextClassLoader) {
        Thread created = Thread.ofPlatform()
                .name("mcvulkanrt-renderer-submission-" + owner.rendererEpoch())
                .daemon(true)
                .unstarted(() -> runWorker(contextClassLoader));
        workerThread = created;
        owner.workerStarted();
        created.start();
        Thread.ofPlatform()
                .name("mcvulkanrt-renderer-termination-" + owner.rendererEpoch())
                .daemon(true)
                .start(() -> awaitWorkerTermination(created));
    }

    <T> RtCommandAdmission<T> enqueue(
            RtSubmissionCommand.Kind kind,
            Object payload,
            long subjectRevision
    ) {
        RtCommandAdmission<T> admission = owner.admit(commands, kind, payload, subjectRevision);
        if (admission.accepted()) wakeWorker();
        return admission;
    }

    void signalClose() {
        wakeWorker();
    }

    int queueDepth() {
        return commands.size();
    }

    int queueCapacity() {
        return commands.size() + commands.remainingCapacity();
    }

    boolean awaitTermination(java.time.Duration timeout) throws InterruptedException {
        Thread worker = workerThread;
        if (worker == null || !worker.isAlive()) return true;
        if (worker == Thread.currentThread() || timeout.isZero()) return false;
        return worker.join(timeout);
    }

    private void runWorker(ClassLoader contextClassLoader) {
        Thread.currentThread().setContextClassLoader(
                contextClassLoader == null ? RtSubmissionLane.class.getClassLoader() : contextClassLoader
        );
        RtProviderSession session = openAndValidate();
        boolean providerUsable = session != null;
        long processedSinceHealthSample = 0L;

        while (true) {
            try {
                wakeups.acquire();
                wakeupPending.set(false);
            } catch (InterruptedException interrupted) {
                if (!owner.closeRequested()) {
                    providerUsable = false;
                    owner.markTerminalFailure(RtLifecycleFailureCode.WORKER_INTERRUPTED, interrupted);
                }
            }

            RtSubmissionCommand<?> command;
            while ((command = commands.poll()) != null) {
                if (providerUsable) {
                    providerUsable = processCommand(session, command);
                    processedSinceHealthSample++;
                    if (providerUsable && (processedSinceHealthSample & HEALTH_SAMPLE_MASK) == 0L) {
                        providerUsable = owner.refreshProviderEvidence(session);
                    }
                } else {
                    owner.failUnprocessed(command, RtLifecycleFailureCode.PROVIDER_TERMINAL_FAILURE);
                }
            }

            if (owner.closeRequested() && commands.isEmpty() && owner.inFlight() == 0) break;
        }

        closeResult = closeOwnedSession(session);
    }

    private void awaitWorkerTermination(Thread worker) {
        boolean interrupted = false;
        while (worker.isAlive()) {
            try {
                worker.join();
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        CloseResult result = closeResult;
        if (result == null) {
            result = new CloseResult(
                    RtLifecycleFailureCode.WORKER_INTERRUPTED,
                    new IllegalStateException("renderer submission worker terminated without close evidence"),
                    false,
                    0L
            );
        }
        owner.closeCompleted(
                result.failureCode(),
                result.failure(),
                result.queueEmpty(),
                result.durationNanos()
        );
        if (interrupted) Thread.currentThread().interrupt();
    }

    private RtProviderSession openAndValidate() {
        long started = System.nanoTime();
        try {
            RtProviderSession session = RtProviderSession.open(
                    rendererFactory,
                    rendererConfig,
                    requireVulkanInterop
            );
            owner.providerOpened(
                    session.initialEvidence(),
                    session.vulkanInteropAvailable(),
                    System.nanoTime() - started
            );
            return session;
        } catch (Throwable failure) {
            owner.providerOpenFailed(
                    mapOpenFailure(failure),
                    failure,
                    System.nanoTime() - started
            );
            return null;
        }
    }

    private boolean processCommand(
            RtProviderSession session,
            RtSubmissionCommand<?> command
    ) {
        command.markStarted(System.nanoTime());
        owner.commandStarted();
        long resultRevision = NO_REVISION;
        RtLifecycleTrace.ResultCode resultCode = RtLifecycleTrace.ResultCode.ACCEPTED;
        RtLifecycleFailureCode failureCode = RtLifecycleFailureCode.NONE;
        boolean providerUsable = true;
        boolean refreshAfterFramePoll = false;
        Object completionResult = null;
        RtLifecycleException completionFailure = null;
        try {
            if (command.kind() == RtSubmissionCommand.Kind.APPLY) {
                SceneTransaction transaction = (SceneTransaction) command.payload();
                RayTracingRenderer.SceneUpdateResult result = session.apply(transaction);
                resultRevision = result.acceptedSceneRevision();
                completionResult = result;
            } else if (command.kind() == RtSubmissionCommand.Kind.FRAME) {
                RenderFrameRequest request = (RenderFrameRequest) command.payload();
                RayTracingRenderer.FrameSubmissionAttempt attempt = session.trySubmit(request);
                if (attempt instanceof RayTracingRenderer.FrameSubmitted submitted) {
                    resultRevision = submitted.submission().scheduledSceneRevision();
                } else {
                    owner.frameDeferred();
                    resultCode = RtLifecycleTrace.ResultCode.DEFERRED;
                }
                completionResult = attempt;
            } else {
                VulkanFrameInterop.FramePollResult poll = session.pollLatestFrame();
                if (poll instanceof VulkanFrameInterop.FrameAvailable available) {
                    resultRevision = available.lease().descriptor().renderedSceneRevision();
                    refreshAfterFramePoll = true;
                }
                completionResult = poll;
            }
            owner.commandSucceeded();
            if (refreshAfterFramePoll) {
                // A handed-out lease is an ownership transition, not a periodic health sample.
                // Observe immediately so the completion and lifecycle snapshot cannot advertise
                // zero lease debt after returning a live frame lease.
                providerUsable = owner.refreshProviderEvidence(session);
                if (providerUsable && owner.shouldSampleProviderDiagnostics()) {
                    owner.recordProviderDiagnostics(session.diagnostics());
                }
            }
        } catch (Throwable failure) {
            failureCode = mapCommandFailure(failure);
            resultCode = RtLifecycleTrace.ResultCode.FAILED;
            completionFailure = new RtLifecycleException(
                    failureCode,
                    "renderer command failed: " + failure.getClass().getName(),
                    failure
            );
            owner.commandFailed();
            if (failureCode == RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION) {
                providerUsable = false;
                owner.markTerminalFailure(
                        RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                        failure
                );
            } else {
                providerUsable = owner.refreshProviderEvidence(session);
            }
        } finally {
            owner.commandFinished(command, resultRevision, resultCode, failureCode, commands.size());
        }
        // Completion is the public handoff. Publish it only after counters and trace evidence are
        // committed, so an awakened consumer can never observe a half-finished host command.
        long completedNanos = System.nanoTime();
        if (completionFailure == null) {
            command.succeed(completionResult, completedNanos);
        } else {
            command.fail(completionFailure, completedNanos);
        }
        return providerUsable;
    }

    private CloseResult closeOwnedSession(RtProviderSession session) {
        long started = System.nanoTime();
        RtLifecycleFailureCode failureCode = RtLifecycleFailureCode.NONE;
        Throwable failure = null;

        if (session != null) {
            RtProviderSession.CloseEvidence close = session.closeAndObserve();
            if (close.before() != null) {
                owner.applyProviderEvidence(close.before());
                if (close.before().outstandingGpuFrameLeases() != 0) {
                    failureCode = RtLifecycleFailureCode.OUTSTANDING_GPU_FRAME_LEASES;
                    failure = new IllegalStateException("GPU frame leases remained outstanding before close");
                }
            } else {
                failureCode = RtLifecycleFailureCode.CLOSE_OBSERVATION_FAILED;
                failure = close.beforeObservationFailure();
            }

            if (close.closeFailure() != null) {
                failureCode = RtLifecycleFailureCode.CLOSE_FAILED;
                failure = close.closeFailure();
            }

            if (close.after() != null) {
                owner.applyProviderEvidence(close.after());
                if (!close.after().cleanlyClosed() && close.closeFailure() == null) {
                    failureCode = RtLifecycleFailureCode.CLOSE_DEBT_REMAINS;
                    failure = new IllegalStateException("provider close left lifecycle or resource debt");
                }
            } else if (close.closeFailure() == null) {
                failureCode = RtLifecycleFailureCode.CLOSE_OBSERVATION_FAILED;
                failure = close.afterObservationFailure();
            }
        } else {
            owner.providerAbsentAtClose();
        }

        return new CloseResult(failureCode, failure, commands.isEmpty(), System.nanoTime() - started);
    }

    private record CloseResult(
            RtLifecycleFailureCode failureCode,
            Throwable failure,
            boolean queueEmpty,
            long durationNanos
    ) {
    }

    private void wakeWorker() {
        if (wakeupPending.compareAndSet(false, true)) wakeups.release();
    }

    private static RtLifecycleFailureCode mapOpenFailure(Throwable failure) {
        if (failure instanceof RtProviderSession.MissingVulkanInteropException) {
            return RtLifecycleFailureCode.VULKAN_INTEROP_MISSING;
        }
        if (failure instanceof RtProviderSession.OpenReturnedNullException) {
            return RtLifecycleFailureCode.OPEN_RETURNED_NULL;
        }
        if (failure instanceof RtProviderSession.OpenCleanupException) {
            return RtLifecycleFailureCode.OPEN_FAILURE_CLEANUP_FAILED;
        }
        return RtLifecycleFailureCode.OPEN_FAILED;
    }

    private static RtLifecycleFailureCode mapCommandFailure(Throwable failure) {
        if (failure instanceof RtProviderSession.ProviderContractException) {
            return RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION;
        }
        if (failure instanceof SubmissionRejectedException) {
            return RtLifecycleFailureCode.PROVIDER_BACKPRESSURE;
        }
        if (failure instanceof SceneRevisionException) {
            return RtLifecycleFailureCode.SCENE_REVISION_REJECTED;
        }
        if (failure instanceof SceneValidationException) {
            return RtLifecycleFailureCode.SCENE_VALIDATION_REJECTED;
        }
        if (failure instanceof SubmissionOrderException) {
            return RtLifecycleFailureCode.SUBMISSION_ORDER_REJECTED;
        }
        if (failure instanceof RendererStateException) {
            return RtLifecycleFailureCode.PROVIDER_STATE_REJECTED;
        }
        if (failure instanceof RendererDeviceException) {
            return RtLifecycleFailureCode.PROVIDER_DEVICE_FAILURE;
        }
        if (failure instanceof RendererException) {
            return RtLifecycleFailureCode.PROVIDER_REJECTED;
        }
        return RtLifecycleFailureCode.COMMAND_FAILED;
    }
}
