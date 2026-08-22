package top.ceroxe.mcvulkanrt.renderer;

import java.util.Iterator;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.bridge.SemanticSubmissionAdapter;
import top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage;
import top.ceroxe.rt.renderer.api.CommandExecutionEvidence;
import top.ceroxe.rt.renderer.api.FrameCompositionEvidence;
import top.ceroxe.rt.renderer.api.FramePresentationEvidence;
import top.ceroxe.rt.renderer.api.FrameCompositionRequest;
import top.ceroxe.rt.renderer.api.ResourceTransactionEvidence;

/**
 * Render-thread owner for the executable RendererAPI path.
 *
 * <p>Startup, capture attachment, RT submission and composition all live here so a mixin only
 * marks the vanilla world interval.  Every failure is retained as a bounded reason and leaves the
 * vanilla world path untouched.  No background worker, queue, frame history, or borrowed payload
 * escapes this owner.</p>
 */
public final class RendererApiRuntime implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/RendererAPI");
    /** Hard isolation switch while G2 is audited as a backend-neutral contract. */
    private static final boolean G3_ISOLATED = true;
    private static final RendererApiRuntime DORMANT = new RendererApiRuntime();
    private static volatile RendererApiRuntime current = DORMANT;

    private final RendererApiSession session;
    private final RendererApiFrameProvider frames;
    private final RendererApiFrameConsumer consumer;
    private final SemanticSubmissionAdapter capture;
    private final RtCaptureCoordinator coordinator;
    /** Shared latest-only renderer execution path. */
    private final RendererApiExecutionPath executionPath;
    /** Retained only for compatibility with old diagnostic helpers; never used by terminal path. */
    private RendererApiFrameProvider.PreparedFrame deferredPrepared;
    private String lastDeferredReason;
    private long deferredReadinessChecks;
    private PendingTrace pendingTrace;
    private PendingComposition pendingConsumerComposition;
    /** Final composition identity awaiting the host's real present callback. */
    private FrameCompositionRequest pendingComposition;
    private FrameCompositionEvidence pendingCompositionEvidence;
    /**
     * A world capture has ended, but the encoder that owns its resource writes has not reached its
     * native terminal submit yet.  This is a boolean boundary marker, never a retained capture
     * payload or host OpenGL handle.
     */
    private boolean awaitingTerminalSubmit;
    private String lastFailure;
    /** Bounded failure telemetry: every rejection remains countable without synchronous log I/O per frame. */
    private long failureCount;
    private String lastFailureLogKey;
    private long presentedFrameCount;
    private long firstPresentedNanos = -1L;
    private long lastPresentedNanos = -1L;
    /** Once a real RT frame has been displayed, world frames must never fall back to vanilla. */
    private boolean takeoverLatched;
    /** Set only for a host frame whose vanilla world interval reached its terminal boundary. */
    private boolean worldFrameRequiresRt;
    private long suppressedVanillaPresents;
    private boolean closed;

    private RendererApiRuntime() {
        session = null;
        frames = null;
        consumer = null;
        capture = null;
        coordinator = null;
        executionPath = null;
        pendingComposition = null;
        pendingCompositionEvidence = null;
        awaitingTerminalSubmit = false;
        closed = true;
        presentedFrameCount = 0L;
        takeoverLatched = false;
        worldFrameRequiresRt = false;
        suppressedVanillaPresents = 0L;
    }

    private RendererApiRuntime(RendererApiSession session, RendererApiFrameProvider frames,
            RendererApiFrameConsumer consumer,
            SemanticSubmissionAdapter capture, RtCaptureCoordinator coordinator) {
        this.session = Objects.requireNonNull(session, "session");
        this.frames = Objects.requireNonNull(frames, "frames");
        this.consumer = Objects.requireNonNull(consumer, "consumer");
        this.capture = Objects.requireNonNull(capture, "capture");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.executionPath = new RendererApiExecutionPath(session, frames);
    }

    /** Starts the runtime only when explicitly requested. */
    public static RendererApiRuntime start(SemanticSubmissionAdapter capture,
            RtCaptureCoordinator coordinator) {
        Objects.requireNonNull(capture, "capture");
        Objects.requireNonNull(coordinator, "coordinator");
        if (G3_ISOLATED) {
            LOGGER.info("RendererAPI runtime isolated while G2 platform-neutral contract is under audit");
            return DORMANT;
        }
        if (!Boolean.getBoolean("mcvulkanrt.rt.enabled")) {
            LOGGER.info("RendererAPI runtime dormant; set mcvulkanrt.rt.enabled=true to request RT takeover");
            return DORMANT;
        }
        if (current.active()) return current;
        RendererApiSession opened = null;
        RendererApiRuntimeProvider.RuntimePlan plan = null;
        try {
            RendererApiRuntimeProvider provider = discoverProvider();
            if (provider == null) {
                LOGGER.warn("RendererAPI runtime unavailable: no provider service was discovered "
                        + "manifestPresent={} providerPropertyPresent={} serviceProviderPresent={}",
                        hasTextProperty("mcvulkanrt.renderer.shaderPackManifest"),
                        hasTextProperty("mcvulkanrt.renderer.provider"),
                        RendererApiRuntimeProviderRegistry.current().isPresent());
                return DORMANT;
            }
            plan = Objects.requireNonNull(provider.create(),
                    "provider runtime plan");
            int maximumResources = Integer.getInteger("mcvulkanrt.renderer.maximumResources", 262_144);
            if (maximumResources <= 0) throw new IllegalArgumentException("renderer maximumResources must be positive");
            // The provider owns the RT draw assembly.  Mirroring every vanilla graphics command
            // here would execute the same raster work twice and reintroduce the old per-draw cost.
            opened = RendererApiSession.openResourceOnly(plan.preset(), capture.assets(), maximumResources);
            RendererApiCapabilityGate.requireRtTakeover(opened.renderer().renderingSemanticCapabilities());
            coordinator.enable();
            RendererApiRuntime runtime = new RendererApiRuntime(opened, plan.frames(), plan.consumer(), capture,
                    coordinator);
            current = runtime;
            LOGGER.info("RendererAPI runtime active preset={} provider={} captureAttached=true",
                    plan.preset(), provider.getClass().getName());
            return runtime;
        } catch (RuntimeException failure) {
            if (plan != null) {
                closeIfNeeded(plan.frames());
                closeIfNeeded(plan.consumer());
            }
            if (opened != null) opened.close();
            LOGGER.warn("RendererAPI runtime unavailable; vanilla rendering remains authoritative: "
                    + "reason={} cause={}", failure.toString(), rootCause(failure));
            return DORMANT;
        }
    }

    public static RendererApiRuntime current() {
        return current;
    }

    /** Returns whether the RT integration is intentionally unavailable in this build. */
    public static boolean g3Isolated() {
        return G3_ISOLATED;
    }

    public boolean active() {
        return session != null && !closed;
    }

    /** Opens the projector readiness window before vanilla begins the world interval. */
    public void worldFrameBegin() {
        if (!active()) return;
        worldFrameRequiresRt = takeoverLatched;
        coordinator.setCaptureAdmissionAllowed(executionPath.canAcceptFrame());
        session.projector().beginFrame();
    }

    /**
     * Marks a finished world interval for processing at the terminal encoder submit boundary.
     *
     * <p>The LevelRenderer return point precedes {@code GlCommandEncoder.submit()}.  Processing
     * here used to race the captured write transaction and made every resource appear merely
     * accepted instead of GPU-ready.  No OpenGL view or captured payload is retained: both are
     * reacquired or consumed synchronously only after the submit callback.</p>
     */
    public void worldFrameReady() {
        if (!active()) return;
        if (awaitingTerminalSubmit) {
            fail("previous world capture did not reach a terminal OpenGL submit");
            return;
        }
        awaitingTerminalSubmit = true;
        worldFrameRequiresRt = true;
    }

    /**
     * Runs immediately after the native terminal encoder submit that consumes the captured world
     * commands.  The mixin invokes this only after forwarding {@code submitted(...)} to the
     * capture stream, which in turn publishes the exact resource and command transactions.
     */
    public void terminalCommandsSubmitted() {
        if (!active() || !awaitingTerminalSubmit) return;
        awaitingTerminalSubmit = false;
        tryAdmitCompleted(currentHostTarget());
        enqueueCompletedWorldCapture();
    }

    /**
     * Publishes a bounded owned work item. The terminal callback performs only validation,
     * small metadata snapshots, and an atomic latest-frame exchange; BLAS/TLAS/API submission and
     * composition are performed by the bounded renderer worker.
     */
    private void enqueueCompletedWorldCapture() {
        SemanticFramePackage frame = coordinator.pollLatestSemanticFramePackage().orElse(null);
        if (frame == null) return;
        try {
            // A projected resource batch is independent of RT frame completeness.  It must reach
            // the serialized worker even when this world interval is rejected, otherwise one
            // incomplete draw stream can strand ACCEPTED generations forever.
            executionPath.offer(frame);
        } catch (RuntimeException failure) {
            frame.close();
            fail("renderer frame admission failed: " + failure);
        }
    }

    /** Imports only a GPU-complete result; the OpenGL consumer remains Render-thread confined. */
    private void tryAdmitCompleted(RendererApiFrameConsumer.HostFrameTarget target) {
        RendererApiExecutionWorker.Result result = executionPath.completed();
        if (result == null) return;
        if (result.state() == RendererApiExecutionWorker.State.WAITING_RESOURCE
                || result.state() == RendererApiExecutionWorker.State.WAITING_TRACE
                || result.state() == RendererApiExecutionWorker.State.WAITING_COMPOSITION) {
            // Waiting is a durable phase boundary, not a rejection. Requeue exactly the same
            // owned Work and let the next render-thread heartbeat advance one phase.
            executionPath.resume(result);
            return;
        }
        if (result.state() != RendererApiExecutionWorker.State.COMPLETED) {
            executionPath.acknowledge(result);
            fail(result.failure());
            return;
        }
        if (target == null) return;
        RendererApiExecutionWorker.Continuation continuation = result.continuation();
        FrameCompositionRequest request = continuation.compositionRequest();
        FrameCompositionEvidence composition = result.composition();
        try {
            FramePresentationEvidence accepted = RendererApiFrameConsumer.requireConsumerAccepted(
                    consumer.consume(session::renderer, composition, target));
            pendingComposition = request;
            pendingCompositionEvidence = composition;
            executionPath.acknowledge(result);
            LOGGER.info("RendererAPI RT frame admitted to OpenGL consumer sequence={} consumer={}"
                            + " workerThread={}", request.frameSequence(),
                    accepted.consumerSequence().orElse(-1L), Thread.currentThread().getName());
        } catch (RuntimeException failure) {
            executionPath.acknowledge(result);
            fail("RT consumer admission failed: " + failure);
        }
    }

    /** Consumes exactly one completed world capture after its source transaction has closed. */
    private void consumeCompletedWorldCapture(RendererApiFrameConsumer.HostFrameTarget target) {
        if (!Boolean.getBoolean("mcvulkanrt.allowLegacySynchronousRenderer")) {
            throw new IllegalStateException("synchronous renderer execution path is disabled; use the bounded worker");
        }
        if (target == null) {
            fail("Minecraft main render target has no OpenGL color view after terminal submit");
            return;
        }
        RendererApiFrameProvider.PreparedFrame prepared = null;
        boolean reservationFinalized = false;
        boolean traceAccepted = false;
        try {
            session.projector().reapCompletedRetirements();
        } catch (RuntimeException failure) {
            fail("resource retirement failed: " + failure);
            close();
            return;
        }
        SemanticFramePackage frame = coordinator.pollLatestSemanticFramePackage().orElse(null);
        if (frame == null) return;
        if (!frame.complete()) {
            frame.close();
            fail("capture rejected: " + frame.world().rejection());
            return;
        }
        try {
            // The world coordinator only proves that its own flat snapshot is complete.  The
            // resource projector has an independent exactness ledger for API formats, uploads,
            // copies, and lifetime evidence; both must pass before a provider can trace.
            session.projector().projectionFrameSnapshot().requireComplete();
            frames.beforePrepare(session.renderer());
            prepared = frames.prepare(frame).orElse(null);
            if (prepared == null) {
                String providerFailure = frames.lastFailure();
                fail(providerFailure == null || providerFailure.isBlank()
                        ? "provider did not produce an exact RT frame"
                        : "provider did not produce an exact RT frame: " + providerFailure);
                return;
            }
            if (prepared.submission().sequence() != frame.sequence()
                    || prepared.submission().width() != frame.width()
                    || prepared.submission().height() != frame.height()
                    || prepared.composition().frameSequence() != frame.sequence()
                    || prepared.composition().width() != frame.width()
                    || prepared.composition().height() != frame.height()) {
                fail("provider returned an RT frame for a different capture sequence or extent");
                return;
            }
            if (prepared.resources().isPresent()) {
                ResourceTransactionEvidence resources = session.submitProviderResources(
                        prepared.resources().orElseThrow());
                if (resources.outcome() != ResourceTransactionEvidence.Outcome.ACCEPTED) {
                    reservationFinalized = true;
                    frames.onFrameRejected(prepared, "provider resource transaction rejected: " + resources.detail());
                    fail("provider resource transaction rejected: " + resources.detail());
                    return;
                }
                frames.onResourcesAccepted(prepared, resources);
            }
            Optional<String> unreadable = session.firstUnreadableGeneration(prepared.submission());
            if (unreadable.isPresent()) {
                deferredPrepared = prepared;
                reservationFinalized = true;
                recordDeferred(unreadable.orElseThrow());
                return;
            }
            CommandExecutionEvidence trace = session.submitRayTracing(prepared.submission());
            if (!trace.outcome().accepted()) {
                frames.onFrameRejected(prepared, "RT command rejected: " + trace.detail());
                reservationFinalized = true;
                fail("RT command rejected: " + trace.detail());
                return;
            }
            // The RT transaction has escaped to the renderer.  Even if composition or the host
            // consumer fails below, its AS/output reservations are now real and must not be
            // rolled back as if the command had never been admitted.
            traceAccepted = true;
            reservationFinalized = true;
            frames.onTraceAccepted(prepared, trace);
            if (!trace.outcome().outputProduced()) {
                pendingTrace = new PendingTrace(prepared, trace);
                lastFailure = "RT trace accepted; waiting for exact OUTPUT_PRODUCED evidence transaction="
                        + trace.transactionSequence();
                LOGGER.info("RendererAPI RT trace accepted; composition deferred until OUTPUT_PRODUCED "
                                + "frameSequence={} transactionSequence={} outcome={}",
                        frame.sequence(), trace.transactionSequence(), trace.outcome());
                return;
            }
            finishAcceptedTrace(prepared, trace, target);
        } catch (RuntimeException failure) {
            if (prepared != null && !traceAccepted && !reservationFinalized) {
                try {
                    frames.onFrameRejected(prepared, "RT frame failed before command acceptance: "
                            + failure.getMessage());
                } catch (RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            fail("RT frame failed: " + failure);
        } finally {
            // The capture layer owns promoted bytes only through provider preparation. Once the provider has
            // materialized its API transaction, source-close notifications may release those
            // bounded assets without invalidating an in-flight API generation.
            frame.close();
        }
    }

    /**
     * Rechecks exactly one previously prepared provider frame after a later terminal submission.
     * The generic command API only permits cross-transaction reads after GPU_READY; dropping the
     * frame at ACCEPTED would make that contract impossible to satisfy without fabricating
     * readiness or re-reading expired source input.
     */
    private void resumeDeferredFrame(RendererApiFrameConsumer.HostFrameTarget target) {
        RendererApiFrameProvider.PreparedFrame prepared = deferredPrepared;
        if (prepared == null) return;
        if (target == null) {
            recordDeferred("Minecraft main render target has no OpenGL color view after terminal submit");
            return;
        }
        if (prepared.submission().width() != target.width() || prepared.submission().height() != target.height()) {
            rejectDeferred("host render target extent changed while RT frame awaited GPU readiness");
            return;
        }
        boolean traceAccepted = false;
        try {
            session.projector().reapCompletedRetirements();
            frames.beforePrepare(session.renderer());
            Optional<String> unreadable = session.firstUnreadableGeneration(prepared.submission());
            if (unreadable.isPresent()) {
                recordDeferred(unreadable.orElseThrow());
                return;
            }
            CommandExecutionEvidence trace = session.submitRayTracing(prepared.submission());
            if (!trace.outcome().accepted()) {
                rejectDeferred("RT command rejected: " + trace.detail());
                return;
            }
            traceAccepted = true;
            deferredPrepared = null;
            lastDeferredReason = null;
            deferredReadinessChecks = 0L;
            frames.onTraceAccepted(prepared, trace);
            if (!trace.outcome().outputProduced()) {
                pendingTrace = new PendingTrace(prepared, trace);
                lastFailure = "RT trace accepted after readiness; waiting for exact OUTPUT_PRODUCED evidence transaction="
                        + trace.transactionSequence();
                LOGGER.info("RendererAPI RT trace accepted after readiness; composition deferred until "
                                + "OUTPUT_PRODUCED frameSequence={} transactionSequence={} outcome={}",
                        prepared.submission().sequence(), trace.transactionSequence(), trace.outcome());
                return;
            }
            finishAcceptedTrace(prepared, trace, target);
        } catch (RuntimeException failure) {
            if (!traceAccepted && deferredPrepared != null) {
                try {
                    rejectDeferred("deferred RT frame failed before command acceptance: " + failure.getMessage());
                } catch (RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            fail("deferred RT frame failed: " + failure);
        }
    }

    /**
     * Polls the one accepted RT transaction without consuming a newer capture. RendererAPI
     * identifies completion by its authoritative transaction sequence, not Minecraft's capture
     * sequence, so composition cannot be attempted until the exact output evidence exists.
     */
    private void resumeAcceptedTrace(RendererApiFrameConsumer.HostFrameTarget target) {
        PendingTrace pending = pendingTrace;
        if (pending == null) return;
        if (target == null) {
            fail("Minecraft main render target has no OpenGL color view while RT output is pending");
            return;
        }
        CommandExecutionEvidence currentEvidence = session.renderer()
                .commandExecutionEvidence(pending.trace().transactionSequence())
                .orElse(pending.trace());
        if (currentEvidence.outcome() == CommandExecutionEvidence.Outcome.REJECTED
                || currentEvidence.outcome() == CommandExecutionEvidence.Outcome.BLOCKED) {
            pendingTrace = null;
            fail("RT output transaction failed before composition: " + currentEvidence.detail());
            return;
        }
        if (!currentEvidence.outcome().outputProduced()) {
            lastFailure = "RT trace still has no exact OUTPUT_PRODUCED evidence transaction="
                    + currentEvidence.transactionSequence() + " outcome=" + currentEvidence.outcome();
            return;
        }
        pendingTrace = null;
        try {
            finishAcceptedTrace(pending.prepared(), currentEvidence, target);
        } catch (RuntimeException failure) {
            fail("RT output became complete but composition/presentation failed: " + failure);
        }
    }

    /** Polls composition's own GPU fence before asking the provider for an external frame lease. */
    private void resumePendingComposition(RendererApiFrameConsumer.HostFrameTarget target) {
        PendingComposition pending = pendingConsumerComposition;
        if (pending == null) return;
        if (target == null) {
            fail("Minecraft main render target has no OpenGL color view while composition is pending");
            return;
        }
        FrameCompositionEvidence evidence = session.compositionEvidence(pending.request().frameSequence());
        if (evidence.outcome() == FrameCompositionEvidence.Outcome.REJECTED) {
            pendingConsumerComposition = null;
            fail("composition failed before external presentation: " + evidence.detail());
            return;
        }
        if (evidence.outcome() != FrameCompositionEvidence.Outcome.GPU_COMPLETED) {
            lastFailure = "composition submitted but its output slot is not GPU-complete frameSequence="
                    + pending.request().frameSequence() + " outcome=" + evidence.outcome();
            return;
        }
        pendingConsumerComposition = null;
        try {
            finishComposedFrame(pending.request(), evidence, target);
        } catch (RuntimeException failure) {
            fail("composition became GPU-complete but external presentation failed: " + failure);
        }
    }

    /** Composes only after exact API output evidence and hands the image to the host consumer. */
    private void finishAcceptedTrace(RendererApiFrameProvider.PreparedFrame prepared,
            CommandExecutionEvidence trace, RendererApiFrameConsumer.HostFrameTarget target) {
        if (!trace.outcome().outputProduced()) {
            throw new IllegalArgumentException("cannot compose an RT trace without OUTPUT_PRODUCED evidence");
        }
        FrameCompositionRequest compositionRequest = frames.compositionFor(prepared, trace);
        FrameCompositionEvidence composition = session.composeFrame(compositionRequest);
        if (composition.outcome() == FrameCompositionEvidence.Outcome.REJECTED) {
            throw new IllegalStateException("composition rejected: " + composition.detail());
        }
        requireCompositionMatch(compositionRequest, composition);
        if (composition.outcome() != FrameCompositionEvidence.Outcome.GPU_COMPLETED) {
            pendingConsumerComposition = new PendingComposition(compositionRequest);
            lastFailure = "composition submitted; waiting for provider-owned output slot to become GPU-complete "
                    + "frameSequence=" + compositionRequest.frameSequence();
            LOGGER.info("RendererAPI composition submitted; external consumer deferred until GPU_COMPLETED "
                            + "frameSequence={} outcome={}",
                    compositionRequest.frameSequence(), composition.outcome());
            return;
        }
        finishComposedFrame(compositionRequest, composition, target);
    }

    /** Imports one provider-owned frame only after the composition fence has completed. */
    private void finishComposedFrame(FrameCompositionRequest compositionRequest,
            FrameCompositionEvidence composition, RendererApiFrameConsumer.HostFrameTarget target) {
        FramePresentationEvidence accepted = RendererApiFrameConsumer.requireConsumerAccepted(
                consumer.consume(session::renderer, composition, target));
        // Keep only bounded identities needed by the later reverse evidence check. The captured
        // frame, command list and borrowed objects never escape this callback.
        pendingComposition = compositionRequest;
        pendingCompositionEvidence = composition;
        LOGGER.info("RendererAPI RT frame accepted sequence={} trace=OUTPUT_PRODUCED composition={} consumer={}",
                compositionRequest.frameSequence(), composition.outcome(),
                accepted.consumerSequence().orElse(-1L));
    }

    /**
     * Retains every readiness rejection in runtime state while keeping the hot failure path
     * bounded.  The first distinct cause and each 256th repeated check are WARN records, so the
     * signal is observable without converting a legitimate fence wait into per-frame log I/O.
     */
    private void recordDeferred(String reason) {
        String checked = Objects.requireNonNull(reason, "deferred reason");
        deferredReadinessChecks = Math.addExact(deferredReadinessChecks, 1L);
        boolean changed = !checked.equals(lastDeferredReason);
        lastDeferredReason = checked;
        lastFailure = "RT frame deferred until captured resources are GPU-ready: " + checked;
        if (changed || (deferredReadinessChecks & 255L) == 0L) {
            LOGGER.warn("RendererAPI RT frame deferred until captured resources are GPU-ready: reason={} checks={}",
                    checked, deferredReadinessChecks);
        }
    }

    /** Releases a provider reservation that can no longer become an exact visible frame. */
    private void rejectDeferred(String reason) {
        RendererApiFrameProvider.PreparedFrame prepared = deferredPrepared;
        deferredPrepared = null;
        lastDeferredReason = null;
        deferredReadinessChecks = 0L;
        if (prepared == null) return;
        frames.onFrameRejected(prepared, reason);
        fail(reason);
    }

    /**
     * The main render target is owned by Minecraft for the whole host frame.  Looking it up at
     * the terminal submit boundary avoids retaining a borrowed view across {@code renderLevel}.
     */
    private static RendererApiFrameConsumer.HostFrameTarget currentHostTarget() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.gameRenderer == null) return null;
        RenderTarget target = minecraft.gameRenderer.mainRenderTarget();
        if (target == null || target.width <= 0 || target.height <= 0) return null;
        GpuTextureView colorView = target.getColorTextureView();
        return colorView == null ? null
                : new RendererApiFrameConsumer.HostFrameTarget(colorView, target.width, target.height);
    }

    /**
     * Called from the real Minecraft surface-present boundary.  Composition and GPU completion
     * are intentionally not promoted to visible evidence before this callback.
     */
    public void hostFramePresented() {
        if (!active()) return;
        try {
            // Worker completion is asynchronous and may occur after the terminal submit callback
            // that launched it. Polling only at that callback strands a completed RT frame until
            // the next world submit, which is especially visible during the first takeover frame.
            // Host-present is the stable render-thread heartbeat, so advance the admission state
            // here while retaining the all-or-nothing consumer and visible-evidence gates.
            RendererApiFrameConsumer.HostFrameTarget target = currentHostTarget();
            tryAdmitCompleted(target);
            resumeAcceptedTrace(target);
            resumePendingComposition(target);
            Optional<FramePresentationEvidence> visible = consumer.onHostPresented();
            if (visible.isEmpty()) return;
            FramePresentationEvidence evidence = RendererApiFrameConsumer.requireVisible(visible.orElseThrow());
            FrameCompositionRequest request = pendingComposition;
            FrameCompositionEvidence composition = pendingCompositionEvidence;
            pendingComposition = null;
            pendingCompositionEvidence = null;
            if (request == null || composition == null) {
                throw new IllegalStateException("visible evidence has no pending composition identity");
            }
            RendererApiReverseFrameEvidence.requireVisible(request, composition, evidence);
            recordPresentedFrame(System.nanoTime());
            takeoverLatched = true;
            worldFrameRequiresRt = false;
            LOGGER.info("RendererAPI RT frame visible consumerSequence={} commandSequence={}",
                    evidence.consumerSequence().orElse(-1L), evidence.commandSequence());
        } catch (RuntimeException failure) {
            fail("host present did not produce visible RT evidence: " + failure);
        }
    }

    /**
     * Decides whether the current acquired host image must remain unpresented. Once takeover has
     * become visible, a world interval without a complete RT composition is held rather than
     * falling back to the vanilla world. The surface remains acquired; Minecraft can continue
     * recording the next frame and a later complete RT copy may present it normally.
     */
    public boolean shouldBlockHostPresent() {
        if (!active()) return false;
        boolean block = takeoverLatched && worldFrameRequiresRt && pendingComposition == null;
        if (block) {
            suppressedVanillaPresents = Math.addExact(suppressedVanillaPresents, 1L);
            if (suppressedVanillaPresents == 1L || (suppressedVanillaPresents & 255L) == 0L) {
                LOGGER.warn("RendererAPI host present blocked: no complete RT world frame; holding last visible RT frame count={}",
                        suppressedVanillaPresents);
            }
        }
        return block;
    }

    public String lastFailure() {
        return lastFailure;
    }

    /** Number of RT frame failures observed since runtime start. */
    public synchronized long failureCount() {
        return failureCount;
    }

    /**
     * Decides whether the host's current surface present may proceed.
     *
     * <p>Before the first real RT frame, a failed provider attempt is intentionally invisible and
     * vanilla remains authoritative. After the first RT frame becomes visible, a world frame
     * without a matching RT composition must not expose the vanilla world. Cancelling the host
     * present keeps the last displayed RT image on screen until the next RT frame is ready. Menu
     * and GUI-only frames have no world-capture requirement and continue through vanilla.</p>
     */
    public boolean allowHostPresent() {
        return !shouldBlockHostPresent();
    }

    /** Package-visible pure rule used by the lifecycle self-test without a native window. */
    static boolean shouldSuppressVanillaPresent(boolean takeoverLatched,
            boolean worldFrameRequiresRt, boolean pendingComposition) {
        return takeoverLatched && worldFrameRequiresRt && !pendingComposition;
    }

    /** Host-present telemetry only; this is never derived from logical Minecraft ticks. */
    public synchronized PresentedFrameStats presentedFrameStats() {
        // Visibility is an evidence fact, not an FPS-sample fact.  The first host-present callback
        // is already enough to prove that an RT image reached the real consumer and was visible;
        // requiring a second timestamp made the HUD report "RT READY" during the entire first
        // takeover frame.  Keep FPS unknown until two monotonic samples exist instead.
        if (!takeoverLatched || presentedFrameCount == 0L || firstPresentedNanos < 0L) {
            return new PresentedFrameStats(active(), false, 0L, Double.NaN);
        }
        long elapsed = lastPresentedNanos - firstPresentedNanos;
        double fps = elapsed <= 0L ? Double.NaN
                : (presentedFrameCount - 1L) * 1_000_000_000.0 / elapsed;
        return new PresentedFrameStats(active(), true, presentedFrameCount, fps);
    }

    private synchronized void recordPresentedFrame(long nowNanos) {
        if (firstPresentedNanos < 0L) firstPresentedNanos = nowNanos;
        lastPresentedNanos = nowNanos;
        presentedFrameCount = Math.addExact(presentedFrameCount, 1L);
    }

    public record PresentedFrameStats(boolean runtimeActive, boolean hasPresentedFrame,
            long presentedFrames, double presentedFps) {
        /** True only after an exact RT frame has reached the host consumer and become visible. */
        public boolean visible() {
            return hasPresentedFrame;
        }
    }

    private record PendingTrace(RendererApiFrameProvider.PreparedFrame prepared,
            CommandExecutionEvidence trace) {
        private PendingTrace {
            Objects.requireNonNull(prepared, "prepared");
            Objects.requireNonNull(trace, "trace");
            if (!trace.outcome().accepted()) {
                throw new IllegalArgumentException("pending trace must be accepted");
            }
        }
    }

    private record PendingComposition(FrameCompositionRequest request) {
        private PendingComposition {
            Objects.requireNonNull(request, "request");
        }
    }

    private void fail(String reason) {
        String checked = Objects.requireNonNull(reason, "reason");
        lastFailure = checked;
        long count = Math.addExact(failureCount, 1L);
        failureCount = count;

        // A rejected frame is still a correctness event, but logging every dynamic draw detail on
        // the Minecraft render thread turns a persistent unsupported primitive into a multi-second
        // stall.  Keep the full reason in memory, retain an exact count, and emit only the first
        // occurrence of a stable category plus every 256th repeat.  The bracketed draw payload is
        // intentionally excluded from the category because it contains frame-varying offsets.
        String category = failureCategory(checked);
        boolean changed = !category.equals(lastFailureLogKey);
        lastFailureLogKey = category;
        if (changed || (count & 255L) == 0L) {
            LOGGER.warn("RendererAPI RT frame not presented: failures={} reason={}", count, checked);
        }
    }

    private static String failureCategory(String reason) {
        int details = reason.indexOf(" [");
        return details < 0 ? reason : reason.substring(0, details);
    }

    private static void requireCompositionMatch(FrameCompositionRequest request,
            FrameCompositionEvidence evidence) {
        if (evidence.frameSequence() != request.frameSequence()
                || evidence.sceneRevision() != request.sceneRevision()
                || evidence.width() != request.width()
                || evidence.height() != request.height()
                || evidence.format() != request.format()) {
            throw new IllegalStateException("composition evidence does not match the requested frame: " + evidence);
        }
    }

    static RendererApiRuntimeProvider discoverProvider() {
        RendererApiRuntimeProvider registered = RendererApiRuntimeProviderRegistry.current().orElse(null);
        if (registered != null) return registered;
        String explicit = System.getProperty("mcvulkanrt.renderer.provider");
        if (explicit != null && !explicit.isBlank()) {
            try {
                Class<?> type = Class.forName(explicit, true, RendererApiRuntime.class.getClassLoader());
                if (!RendererApiRuntimeProvider.class.isAssignableFrom(type)) {
                    throw new IllegalArgumentException("provider does not implement RendererApiRuntimeProvider");
                }
                return (RendererApiRuntimeProvider) type.getConstructor().newInstance();
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("cannot instantiate configured renderer provider: " + explicit,
                        failure);
            }
        }
        String manifest = System.getProperty("mcvulkanrt.renderer.shaderPackManifest");
        if (manifest != null && !manifest.isBlank()) {
            return new RendererApiConfiguredRuntimeProvider();
        }
        if (Boolean.getBoolean("mcvulkanrt.rt.builtin")) {
            return new RendererApiBuiltinRuntimeProvider();
        }
        Iterator<RendererApiRuntimeProvider> providers = ServiceLoader.load(RendererApiRuntimeProvider.class)
                .iterator();
        if (providers.hasNext()) return providers.next();
        // The mod packages a verified captured-buffer provider. Requiring a second JVM property
        // to select it left an enabled renderer runtime permanently dormant when Fabric's nested-JAR
        // class path had no service entry. External providers still win through the explicit
        // registry, property, manifest, or ServiceLoader paths above.
        return new RendererApiBuiltinRuntimeProvider();
    }

    private static boolean hasTextProperty(String name) {
        String value = System.getProperty(name);
        return value != null && !value.isBlank();
    }

    private static String rootCause(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        return current.getClass().getName() + ":" + String.valueOf(current.getMessage());
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (current == this) current = DORMANT;
        coordinator.disable();
        rejectDeferred("RendererAPI runtime closed before deferred frame became GPU-ready");
        executionPath.close();
        pendingComposition = null;
        pendingCompositionEvidence = null;
        pendingTrace = null;
        pendingConsumerComposition = null;
        awaitingTerminalSubmit = false;
        worldFrameRequiresRt = false;
        try {
            consumer.close();
        } finally {
            try {
                closeIfNeeded(frames);
            } finally {
                session.close();
            }
        }
    }

    private static void closeIfNeeded(Object value) {
        if (!(value instanceof AutoCloseable closeable)) return;
        try {
            closeable.close();
        } catch (Exception failure) {
            LOGGER.warn("RendererAPI provider resource close failed: {}", failure.toString());
        }
    }
}
