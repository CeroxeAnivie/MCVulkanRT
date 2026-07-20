package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import org.joml.Vector4f;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtFirstFrontCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtSceneCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundSectionEpoch;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtVisualStabilityTracker;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtScenePresentationGate;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtVisualOutputGate;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanSurfaceFrameTransaction;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.NativeTerrainOwnership;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns the complete RT-to-Minecraft presentation transaction.
 *
 * <p>The controller makes one visual admission decision and then either
 * presents, retains the last committed RT front, or clears fail-closed. It is
 * the sole writer of replacement ownership counters and deferred-presentation
 * tokens, so no caller can partially complete the handoff.</p>
 */
final class RendererPresentationController {
    private static final long INITIAL_LOGS = 4L;
    private static final long LOG_INTERVAL = 128L;
    private static final Vector4f STANDBY_CLEAR_COLOR =
            new Vector4f(92.0F / 255.0F, 148.0F / 255.0F, 224.0F / 255.0F, 1.0F);

    private final RtCore rtCore;
    private final RendererPresentationOwnership ownership;
    private final RtPresentationBridge presentationBridge;
    private final RendererUpdateLoop updateLoop;
    private final RendererForegroundCoordinator foreground;
    private final RtTakeoverTelemetry takeoverTelemetry;
    private final RtTakeoverFlightRecorder flightRecorder;
    private final RtVisualStabilityTracker postVanillaStability;
    private final RtVisualStabilityTracker replacementStability;
    private final AtomicReference<RtTakeoverBridgeTelemetry.Publication> bridgePublication =
            new AtomicReference<>(RtTakeoverBridgeTelemetry.Publication.empty());

    private final AtomicLong attempts = new AtomicLong();
    private final AtomicLong acceptedFrames = new AtomicLong();
    private final AtomicLong failClosedFrames = new AtomicLong();
    private final AtomicLong clearedFailClosedFrames = new AtomicLong();
    private final AtomicLong heldFrames = new AtomicLong();
    private final AtomicLong deferredPreTakeoverFrames = new AtomicLong();
    private final AtomicLong failedFailClosedClears = new AtomicLong();
    private final AtomicLong vanillaFallbackFrames = new AtomicLong();
    private final AtomicLong failedPresentedCallbacks = new AtomicLong();
    private final AtomicLong skippedDisabled = new AtomicLong();
    private final AtomicLong skippedMissingSnapshot = new AtomicLong();
    private final AtomicLong skippedSceneNotReady = new AtomicLong();
    private final AtomicLong skippedPresentation = new AtomicLong();
    private final AtomicReference<DeferredPresentationCommit> deferredMinecraftPresentation =
            new AtomicReference<>();
    private final AtomicLong skippedPostVanillaPresentation = new AtomicLong();
    private final AtomicLong loggedSceneGateSkips = new AtomicLong();
    private final AtomicLong loggedPresentationFrames = new AtomicLong();
    private final AtomicLong lastLoggedPresentationBlits = new AtomicLong();
    private final AtomicLong lastLoggedPresentationFailures = new AtomicLong();

    RendererPresentationController(
            RtCore rtCore,
            RendererPresentationOwnership ownership,
            RtPresentationBridge presentationBridge,
            RendererUpdateLoop updateLoop,
            RendererForegroundCoordinator foreground,
            RtTakeoverTelemetry takeoverTelemetry,
            RtTakeoverFlightRecorder flightRecorder,
            RtVisualStabilityTracker postVanillaStability,
            RtVisualStabilityTracker replacementStability
    ) {
        this.rtCore = Objects.requireNonNull(rtCore, "rtCore");
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.presentationBridge = Objects.requireNonNull(presentationBridge, "presentationBridge");
        this.updateLoop = Objects.requireNonNull(updateLoop, "updateLoop");
        this.foreground = Objects.requireNonNull(foreground, "foreground");
        this.takeoverTelemetry = Objects.requireNonNull(takeoverTelemetry, "takeoverTelemetry");
        this.flightRecorder = Objects.requireNonNull(flightRecorder, "flightRecorder");
        this.postVanillaStability = Objects.requireNonNull(postVanillaStability, "postVanillaStability");
        this.replacementStability = Objects.requireNonNull(replacementStability, "replacementStability");
    }

    void resetWorld() {
        DeferredPresentationCommit deferred = deferredMinecraftPresentation.getAndSet(null);
        if (deferred != null) {
            rtCore.discardDeferredMinecraftVulkanPresentation();
            finishFlightEvent(
                    deferred.flightEvent(),
                    "discardDeferredPresentationOnWorldReset",
                    false,
                    "worldReset"
            );
        }
        ownership.resetWorld();
        bridgePublication.set(RtTakeoverBridgeTelemetry.Publication.empty());
    }

    void observeBridgeFrame(RtTakeoverBridgeTelemetry.Publication publication) {
        bridgePublication.set(Objects.requireNonNull(publication, "publication"));
    }

    RtTakeoverBridgeTelemetry.Publication bridgePublication() {
        return bridgePublication.get();
    }

    boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        return tryReplaceLevelRender(mainRenderTarget, null);
    }

    boolean tryReplaceLevelRender(RenderTarget mainRenderTarget, Runnable onPresented) {
        DeferredPresentationCommit staleDeferredPresentation = deferredMinecraftPresentation.getAndSet(null);
        if (staleDeferredPresentation != null) {
            rtCore.discardDeferredMinecraftVulkanPresentation();
            finishFlightEvent(
                    staleDeferredPresentation.flightEvent(),
                    "discardStaleDeferredPresentation",
                    false,
                    "deferredPresentationNotConsumed"
            );
        }
        attempts.incrementAndGet();
        if (!RendererPresentationPolicy.renderReplacementEnabled()) {
            skippedDisabled.incrementAndGet();
            return false;
        }

        RendererFrameState currentFrameState = updateLoop.latestFrameState();
        long expectedFrameStateSequence = currentFrameState.valid() ? currentFrameState.sequence() : -1L;
        RtCore.SharedFrameState sharedFrameState = RtPresentationBridge.gpuSharedEnabled()
                ? rtCore.latestSharedFrameState()
                : RtCore.SharedFrameState.unavailable();
        long sharedFrameSequence = sharedFrameState.frameStateSequence();
        RtFrameSnapshot snapshot = sharedFrameSequence >= 0L ? null : rtCore.latestFrameSnapshot();
        long flightEvent = beginFlightEvent(currentFrameState, sharedFrameState, snapshot);
        if (sharedFrameSequence < 0L && snapshot == null) {
            skippedMissingSnapshot.incrementAndGet();
            String reason = RtPresentationBridge.gpuSharedEnabled() ? "missingSharedFrame" : "missingSnapshot";
            return finishFlightEvent(
                    flightEvent,
                    "rejectMissingSource",
                    rejectFrame(mainRenderTarget, reason),
                    reason
            );
        }

        RtVisualOutputGate.Decision visualDecision = sharedFrameSequence >= 0L
                ? visualOutputDecision("renderReplacement", sharedFrameState, replacementStability)
                : visualOutputDecision("renderReplacement", snapshot, replacementStability);
        flightRecorder.recordVisualDecision(flightEvent, visualDecision);
        if (sharedFrameSequence >= 0L && !visualDecision.accepted()) {
            flightRecorder.recordForegroundDiagnostic(
                    flightEvent,
                    foreground.committedFrontDiagnostic(),
                    rtCore.nativeTerrainOwnership()
            );
        }
        if (!RendererPresentationPolicy.renderReplacementDecisionAllowsPresentation(visualDecision)) {
            skippedSceneNotReady.incrementAndGet();
            maybeLogGateSkip("renderReplacement", visualDecision);
            if (tryRefreshFreshSharedFrame(
                    mainRenderTarget,
                    sharedFrameState,
                    expectedFrameStateSequence,
                    visualDecision,
                    onPresented,
                    flightEvent
            )) {
                return finishFlightEvent(flightEvent, "refreshFreshSharedFrame", true, visualDecision.reason());
            }
            return finishFlightEvent(
                    flightEvent,
                    "rejectVisualGate",
                    rejectFrame(mainRenderTarget, visualDecision.reason()),
                    visualDecision.reason()
            );
        }

        boolean lateAcquire = sharedFrameSequence >= 0L
                && VulkanSurfaceFrameTransaction.requiresLateAcquire();
        boolean presented = lateAcquire
                ? rtCore.deferMinecraftVulkanPresentation(sharedFrameSequence)
                : rtCore.presentToMinecraftVulkanTarget(mainRenderTarget, sharedFrameSequence);
        if (lateAcquire) {
            if (!presented) {
                skippedPresentation.incrementAndGet();
                return finishFlightEvent(
                        flightEvent,
                        "rejectDeferredPresentationMailbox",
                        rejectFrame(mainRenderTarget, "deferredPresentationMailboxUnavailable"),
                        "deferredPresentationMailboxUnavailable"
                );
            }
            DeferredPresentationCommit deferred = new DeferredPresentationCommit(
                    sharedFrameSequence,
                    sharedFrameState,
                    onPresented,
                    flightEvent,
                    visualDecision.reason()
            );
            if (!deferredMinecraftPresentation.compareAndSet(null, deferred)) {
                rtCore.discardDeferredMinecraftVulkanPresentation();
                throw new IllegalStateException("only one deferred Minecraft presentation may own commit");
            }
            /* The surface-blit boundary owns the actual presentation and foreground commit. */
            return true;
        }
        if (!presented && !presentationBridge.present(
                mainRenderTarget,
                sharedFrameSequence >= 0L ? null : snapshot,
                rtCore,
                expectedFrameStateSequence,
                true
        )) {
            skippedPresentation.incrementAndGet();
            maybeLogPresentation();
            return finishFlightEvent(
                    flightEvent,
                    "rejectPresentationFailure",
                    rejectFrame(mainRenderTarget, "presentationFailed"),
                    "presentationFailed"
            );
        }
        if (sharedFrameSequence >= 0L) {
            presentationBridge.stageFreshVisualPresentation(sharedFrameSequence);
        }
        observePresented(sharedFrameState, onPresented);
        RtFirstFrontCausalityRecorder.dumpOnce("presentFreshFrame", sharedFrameSequence);
        maybeLogPresentation();
        maybeLogAcceptedFrame();
        return finishFlightEvent(flightEvent, "presentFreshFrame", true, visualDecision.reason());
    }

    boolean presentDeferredMinecraftVulkanFrame(RenderTarget mainRenderTarget) {
        DeferredPresentationCommit deferred = deferredMinecraftPresentation.getAndSet(null);
        if (deferred == null) {
            return false;
        }
        boolean presented = rtCore.presentToMinecraftVulkanTarget(
                mainRenderTarget,
                deferred.frameStateSequence()
        );
        if (!presented) {
            rtCore.discardDeferredMinecraftVulkanPresentation();
            skippedPresentation.incrementAndGet();
            finishFlightEvent(
                    deferred.flightEvent(),
                    "rejectDeferredSurfacePresentation",
                    false,
                    "deferredSurfacePresentationFailed"
            );
            return false;
        }
        presentationBridge.stageFreshVisualPresentation(deferred.frameStateSequence());
        observePresented(deferred.sharedFrameState(), deferred.onPresented());
        RtFirstFrontCausalityRecorder.dumpOnce(
                "presentDeferredFreshFrame",
                deferred.frameStateSequence()
        );
        maybeLogPresentation();
        maybeLogAcceptedFrame();
        finishFlightEvent(
                deferred.flightEvent(),
                "presentDeferredFreshFrame",
                true,
                deferred.visualDecisionReason()
        );
        return true;
    }

    private boolean tryRefreshFreshSharedFrame(
            RenderTarget mainRenderTarget,
            RtCore.SharedFrameState sharedFrameState,
            long expectedFrameStateSequence,
            RtVisualOutputGate.Decision visualDecision,
            Runnable onPresented,
            long flightEvent
    ) {
        RtScenePresentationGate.Decision completedFrameDecision = foreground.evaluateCompletedFrame(sharedFrameState);
        boolean completedForegroundCompatible = completedFrameDecision.accepted()
                && RtForegroundSectionEpoch.READY_REASON.equals(completedFrameDecision.reason());
        boolean refreshAllowed = RendererPresentationPolicy.renderReplacementAllowsFreshSharedRefresh(
                visualDecision,
                sharedFrameState.frameStateSequence(),
                expectedFrameStateSequence,
                hasCommittedFrame(),
                completedForegroundCompatible
        );
        flightRecorder.recordRefreshDecision(
                flightEvent,
                completedFrameDecision,
                completedForegroundCompatible,
                refreshAllowed
        );
        if (!refreshAllowed || !presentationBridge.present(
                mainRenderTarget,
                null,
                rtCore,
                expectedFrameStateSequence,
                true,
                sharedFrameState.frameStateSequence()
        )) {
            if (refreshAllowed) {
                skippedPresentation.incrementAndGet();
                maybeLogPresentation();
            }
            return false;
        }
        presentationBridge.stageFreshVisualPresentation(sharedFrameState.frameStateSequence());
        observePresented(sharedFrameState, onPresented);
        RtFirstFrontCausalityRecorder.dumpOnce(
                "refreshFreshSharedFrame",
                sharedFrameState.frameStateSequence()
        );
        maybeLogPresentation();
        maybeLogAcceptedFrame();
        return true;
    }

    private void observePresented(RtCore.SharedFrameState sharedFrameState, Runnable onPresented) {
        acceptedFrames.incrementAndGet();
        ownership.recordAcceptedFrame();
        takeoverTelemetry.observeCompleteRtFrame();
        takeoverTelemetry.observePresentedAndActive(this::admissionSummary);
        if (sharedFrameState.available()) {
            foreground.commitPresentedFrame(sharedFrameState);
            foreground.advanceAfterPresentation();
        }
        runPresentedCallback(onPresented);
    }

    private boolean finishFlightEvent(long flightEvent, String action, boolean success, String resultReason) {
        RendererFrameState frameState = updateLoop.latestFrameState();
        RtSceneCausalityRecorder.recordFrame(
                success
                        ? RtSceneCausalityRecorder.MINECRAFT_TAKEOVER_ACCEPTED
                        : RtSceneCausalityRecorder.MINECRAFT_TAKEOVER_REJECTED,
                frameState.valid() ? frameState.sequence() : -1L,
                ownership.acceptedFrameCount(),
                acceptedFrames.get(),
                success ? 0 : RtSceneCausalityRecorder.takeoverReasonCode(resultReason)
        );
        if (flightEvent >= 0L) {
            flightRecorder.finish(flightEvent, action, success, resultReason, presentationBridge.summary());
        }
        return success;
    }

    private long beginFlightEvent(
            RendererFrameState frameState,
            RtCore.SharedFrameState sharedFrameState,
            RtFrameSnapshot snapshot
    ) {
        if (!flightRecorder.enabled()) {
            return -1L;
        }
        return flightRecorder.begin(
                frameState,
                sharedFrameState,
                snapshot,
                hasCommittedFrame(),
                ownership.acceptedFrameCount(),
                MinecraftRenderFrameTiming.latest(),
                bridgePublication.get().telemetry(),
                rtCore.sceneReadiness(),
                updateLoop.backlogSnapshot(),
                rtCore.nativeFrameTiming(),
                rtCore.nativeDispatchDecision(),
                rtCore.dynamicGenerationState(),
                rtCore.runtimeActivity(),
                presentationBridge.summary()
        );
    }

    private boolean rejectFrame(RenderTarget mainRenderTarget, String reason) {
        if (hasCommittedFrame()) {
            RendererFrameState currentFrameState = updateLoop.latestFrameState();
            long expectedFrameStateSequence = currentFrameState.valid() ? currentFrameState.sequence() : -1L;
            if (rtCore.presentLastPresentedToMinecraftVulkanTarget(mainRenderTarget)
                    || presentationBridge.presentVisualHoldFrame(
                            mainRenderTarget,
                            rtCore,
                            expectedFrameStateSequence
                    )) {
                heldFrames.incrementAndGet();
                maybeLogHeld(reason);
                return true;
            }
            return failClosed(mainRenderTarget, "committedFrameReplayUnavailable:" + reason);
        }
        deferredPreTakeoverFrames.incrementAndGet();
        maybeLogPreTakeoverDeferred(reason);
        return failClosed(mainRenderTarget, "preTakeover:" + reason);
    }

    boolean retainRtOwnershipAfterBridgeFailure(RenderTarget mainRenderTarget, String reason) {
        if (!hasCommittedFrame()) {
            return false;
        }
        return rejectFrame(mainRenderTarget, "bridgeFailure:" + Objects.requireNonNull(reason, "reason"));
    }

    boolean renderReplacementOwnsWorldTail() {
        return RendererPresentationPolicy.renderReplacementEnabled() && hasCommittedFrame();
    }

    boolean capturesDynamicWorldFacts() {
        return RendererPresentationPolicy.renderReplacementEnabled();
    }

    boolean hasCommittedFrame() {
        return ownership.hasCommittedFrame();
    }

    private boolean failClosed(RenderTarget mainRenderTarget, String reason) {
        failClosedFrames.incrementAndGet();
        clearFailClosedTarget(mainRenderTarget);
        maybeLogFailClosed(reason);
        return true;
    }

    private void clearFailClosedTarget(RenderTarget mainRenderTarget) {
        if (mainRenderTarget == null || mainRenderTarget.getColorTexture() == null) {
            return;
        }
        if (!RenderSystem.isOnRenderThread()) {
            failedFailClosedClears.incrementAndGet();
            return;
        }
        try {
            if (mainRenderTarget.useDepth && mainRenderTarget.getDepthTexture() != null) {
                RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
                        mainRenderTarget.getColorTexture(),
                        STANDBY_CLEAR_COLOR,
                        mainRenderTarget.getDepthTexture(),
                        RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE
                );
            } else {
                RenderSystem.getDevice().createCommandEncoder().clearColorTexture(
                        mainRenderTarget.getColorTexture(),
                        STANDBY_CLEAR_COLOR
                );
            }
            clearedFailClosedFrames.incrementAndGet();
        } catch (RuntimeException | LinkageError exception) {
            long failures = failedFailClosedClears.incrementAndGet();
            if (shouldLog(failures)) {
                MCVulkanRT.LOGGER.warn(
                        "rt render replacement fail-closed clear failed: failures={}, target={}x{}",
                        failures,
                        mainRenderTarget.width,
                        mainRenderTarget.height,
                        exception
                );
            }
        }
    }

    private void runPresentedCallback(Runnable callback) {
        if (callback == null) {
            return;
        }
        try {
            callback.run();
        } catch (RuntimeException | LinkageError exception) {
            long failures = failedPresentedCallbacks.incrementAndGet();
            if (shouldLog(failures)) {
                MCVulkanRT.LOGGER.warn(
                        "rt render replacement post-present callback failed: failures={}",
                        failures,
                        exception
                );
            }
        }
    }

    void observePostVanillaPresentation(boolean vanillaWorldFrameGraphExecuted) {
        if (!RtPresentationBridge.enabled() || !vanillaWorldFrameGraphExecuted) {
            maybeLogPresentation();
            return;
        }
        RtVisualOutputGate.Decision visualDecision = postVanillaVisualOutputDecision();
        if (visualDecision != null) {
            skippedPostVanillaPresentation.incrementAndGet();
            maybeLogGateSkip(
                    "presentation",
                    RendererPresentationPolicy.postVanillaPresentationDecision(visualDecision)
            );
        }
        maybeLogPresentation();
    }

    private RtVisualOutputGate.Decision postVanillaVisualOutputDecision() {
        if (RtPresentationBridge.gpuSharedEnabled()) {
            RtCore.SharedFrameState sharedFrameState = rtCore.latestSharedFrameState();
            if (sharedFrameState.available()) {
                return visualOutputDecision("presentation", sharedFrameState, postVanillaStability);
            }
        }
        RtFrameSnapshot snapshot = rtCore.latestFrameSnapshot();
        return snapshot == null ? null : visualOutputDecision("presentation", snapshot, postVanillaStability);
    }

    private RtVisualOutputGate.Decision visualOutputDecision(
            String path,
            RtFrameSnapshot snapshot,
            RtVisualStabilityTracker stabilityTracker
    ) {
        RtSceneReadiness readiness = rtCore.sceneReadiness();
        RendererUpdateLoop.BacklogSnapshot backlog = updateLoop.backlogSnapshot();
        RtScenePresentationGate.Decision strict = RtScenePresentationGate.evaluate(snapshot, readiness, backlog);
        RtScenePresentationGate.Decision candidate =
                RtScenePresentationGate.evaluateVisualOutputCandidate(snapshot, readiness, backlog);
        boolean experiment = RtVisualOutputGate.experimentalVisualOutputEnabled();
        RtVisualOutputGate.Decision visual = RtVisualOutputGate.evaluate(path, experiment ? candidate : strict);
        RtVisualStabilityTracker.Decision stability = stabilityTracker.evaluate(
                snapshot,
                candidate,
                readiness,
                backlog,
                experiment
        );
        return RendererPresentationPolicy.visualDecisionWithStability(visual, strict, stability);
    }

    private RtVisualOutputGate.Decision visualOutputDecision(
            String path,
            RtCore.SharedFrameState sharedFrameState,
            RtVisualStabilityTracker stabilityTracker
    ) {
        Objects.requireNonNull(sharedFrameState, "sharedFrameState");
        if (!sharedFrameState.available()) {
            throw new IllegalArgumentException("shared frame state must be available");
        }
        if (!sharedFrameState.publicationProven()) {
            RtScenePresentationGate.Decision missingProof = RtScenePresentationGate.Decision.rejected(
                    "sharedFramePublicationProofMissing",
                    0.0F
            );
            return RtVisualOutputGate.Decision.rejected("sharedFramePublicationProofMissing", missingProof);
        }

        RtSceneReadiness readiness = rtCore.sceneReadiness();
        RendererUpdateLoop.BacklogSnapshot backlog = updateLoop.backlogSnapshot();
        RtScenePresentationGate.Decision strict = sharedFrameDecision(readiness, backlog);
        RtScenePresentationGate.Decision candidate = foreground.evaluatePresentationFrame(sharedFrameState, readiness);
        boolean experiment = RtVisualOutputGate.experimentalVisualOutputEnabled();
        boolean replacementGate = "renderReplacement".equals(path);
        RtVisualOutputGate.Decision visual = RtVisualOutputGate.evaluate(
                path,
                experiment || replacementGate ? candidate : strict
        );
        RtVisualStabilityTracker.Decision stability = stabilityTracker.evaluate(
                sharedFrameState.frameStateSequence(),
                candidate,
                readiness,
                backlog,
                experiment || replacementGate
        );
        return RendererPresentationPolicy.visualDecisionWithStability(visual, strict, stability);
    }

    static RtScenePresentationGate.Decision sharedFrameDecision(
            RtSceneReadiness readiness,
            RendererUpdateLoop.BacklogSnapshot backlog
    ) {
        Objects.requireNonNull(readiness, "readiness");
        Objects.requireNonNull(backlog, "backlog");
        String strictReason = readiness.frameDispatchBlockReason(backlog);
        if (RtSceneReadiness.READY_REASON.equals(strictReason)) {
            return RtScenePresentationGate.Decision.accepted(strictReason, 1.0F);
        }
        return RtScenePresentationGate.Decision.rejected(strictReason, sharedSectionCoverage(readiness, backlog));
    }

    static float sharedSectionCoverage(
            RtSceneReadiness readiness,
            RendererUpdateLoop.BacklogSnapshot backlog
    ) {
        Objects.requireNonNull(readiness, "readiness");
        Objects.requireNonNull(backlog, "backlog");
        int referenceSections = backlog.rtCoverageReferenceSections();
        if (referenceSections <= 0) {
            return readiness.hasWorldInstances() ? 1.0F : 0.0F;
        }
        return Math.min(1.0F, readiness.builtSectionInstances() / (float) referenceSections);
    }

    String admissionSummary() {
        RendererViewState minecraftView = foreground.latestRendererView();
        RendererUpdateLoop.BacklogSnapshot backlog = updateLoop.backlogSnapshot();
        NativeTerrainOwnership ownership = rtCore.nativeTerrainOwnership();
        return "minecraftView=" + minecraftView.asLogFragment()
                + ", front={committedSections=" + foreground.committedFrontSectionKeys().size()
                + ", frozenSections=" + foreground.bootstrapForegroundSectionKeys().size()
                + ", committedDiagnostic=" + foreground.committedFrontDiagnostic()
                + "}"
                + ", backlog=" + backlog.asLogFragment()
                + ", nativeOwnership={source=" + ownership.sourceSectionKeys().size()
                + ", queued=" + ownership.queuedSectionKeys().size()
                + ", recording=" + ownership.recordingSectionKeys().size()
                + ", gpu=" + ownership.gpuInFlightSectionKeys().size()
                + ", active=" + ownership.activeSectionKeys().size()
                + ", bound=" + ownership.boundSectionKeys().size()
                + ", authoritativeForeground=" + ownership.authoritativeForegroundSectionKeys().size()
                + "}"
                + ", readiness=" + rtCore.sceneReadiness().asLogFragment()
                + ", dynamicGeneration=" + rtCore.dynamicGenerationState().asLogFragment()
                + ", runtime=" + rtCore.runtimeActivity().asLogFragment()
                + ", presentation=" + presentationBridge.summary().asLogFragment();
    }

    /** Immutable authority transferred from world-tail admission to the late surface boundary. */
    private record DeferredPresentationCommit(
            long frameStateSequence,
            RtCore.SharedFrameState sharedFrameState,
            Runnable onPresented,
            long flightEvent,
            String visualDecisionReason
    ) {
        private DeferredPresentationCommit {
            if (frameStateSequence < 0L) {
                throw new IllegalArgumentException("deferred presentation sequence must not be negative");
            }
            sharedFrameState = Objects.requireNonNull(sharedFrameState, "sharedFrameState");
            visualDecisionReason = Objects.requireNonNull(visualDecisionReason, "visualDecisionReason");
            if (!sharedFrameState.available()
                    || sharedFrameState.frameStateSequence() != frameStateSequence
                    || !sharedFrameState.publicationProven()) {
                throw new IllegalArgumentException(
                        "deferred presentation must retain its exact completed publication proof"
                );
            }
        }
    }

    void maybeLogPresentation() {
        if (!RtPresentationBridge.enabled()) {
            return;
        }
        long failures = presentationBridge.failureCount();
        long previousFailures = lastLoggedPresentationFailures.get();
        if (failures > previousFailures
                && lastLoggedPresentationFailures.compareAndSet(previousFailures, failures)) {
            if (shouldLog(failures)) {
                MCVulkanRT.LOGGER.warn(
                        "rt presentation bridge failure: {}",
                        presentationBridge.summary().asLogFragment()
                );
            }
            return;
        }
        if (!presentationBridge.hasPresentedFrame()) {
            return;
        }
        long blits = presentationBridge.blitCount();
        long previousBlits = lastLoggedPresentationBlits.get();
        if (blits == previousBlits || !lastLoggedPresentationBlits.compareAndSet(previousBlits, blits)) {
            return;
        }
        long logged = loggedPresentationFrames.incrementAndGet();
        if (shouldLog(logged)) {
            MCVulkanRT.LOGGER.info(
                    "rt presentation frame ready: {}",
                    presentationBridge.summary().asLogFragment()
            );
        }
    }

    private void maybeLogGateSkip(String path, RtVisualOutputGate.Decision decision) {
        long skipped = loggedSceneGateSkips.incrementAndGet();
        if (shouldLog(skipped)) {
            MCVulkanRT.LOGGER.info(
                    "rt presentation gated path={}, {}, {}, rendererBacklog={}, skippedPostVanillaPresentation={}, skippedRenderReplacementSceneNotReady={}",
                    path,
                    decision.asLogFragment(),
                    rtCore.sceneReadiness().asLogFragment(),
                    updateLoop.backlogSnapshot().asLogFragment(),
                    skippedPostVanillaPresentation.get(),
                    skippedSceneNotReady.get()
            );
        }
    }

    private void maybeLogAcceptedFrame() {
        long frames = acceptedFrames.get();
        long interval = RendererPerformanceMode.highPerformanceDiagnosticsEnabled() ? 16_384L : LOG_INTERVAL;
        if (frames <= INITIAL_LOGS || frames % interval == 0L) {
            MCVulkanRT.LOGGER.info(
                    "rt render replacement frame accepted: attempts={}, frames={}, vanillaFallback={}, failClosed={}, clearedFailClosed={}, held={}, clearFailures={}, skippedDisabled={}, skippedMissingSnapshot={}, skippedSceneNotReady={}, skippedPresentation={}",
                    attempts.get(), frames, vanillaFallbackFrames.get(), failClosedFrames.get(),
                    clearedFailClosedFrames.get(), heldFrames.get(), failedFailClosedClears.get(),
                    skippedDisabled.get(), skippedMissingSnapshot.get(), skippedSceneNotReady.get(),
                    skippedPresentation.get()
            );
        }
    }

    private void maybeLogHeld(String reason) {
        long frames = heldFrames.get();
        if (shouldLog(frames)) {
            MCVulkanRT.LOGGER.info(
                    "rt render replacement front-buffer held: reason={}, attempts={}, held={}, preTakeoverDeferred={}, acceptedFrames={}, vanillaFallback={}, failClosed={}, clearedFailClosed={}, skippedMissingSnapshot={}, skippedSceneNotReady={}, skippedPresentation={}",
                    reason, attempts.get(), frames, deferredPreTakeoverFrames.get(), acceptedFrames.get(),
                    vanillaFallbackFrames.get(), failClosedFrames.get(), clearedFailClosedFrames.get(),
                    skippedMissingSnapshot.get(), skippedSceneNotReady.get(), skippedPresentation.get()
            );
        }
    }

    private void maybeLogPreTakeoverDeferred(String reason) {
        long frames = deferredPreTakeoverFrames.get();
        if (shouldLog(frames)) {
            MCVulkanRT.LOGGER.info(
                    "rt render replacement pre-takeover deferred: reason={}, attempts={}, deferred={}, acceptedFrames={}, held={}, failClosed={}, skippedMissingSnapshot={}, skippedSceneNotReady={}, skippedPresentation={}",
                    reason, attempts.get(), frames, acceptedFrames.get(), heldFrames.get(), failClosedFrames.get(),
                    skippedMissingSnapshot.get(), skippedSceneNotReady.get(), skippedPresentation.get()
            );
        }
    }

    private void maybeLogFailClosed(String reason) {
        long frames = failClosedFrames.get();
        if (shouldLog(frames)) {
            MCVulkanRT.LOGGER.info(
                    "rt render replacement fail-closed: reason={}, attempts={}, failClosed={}, clearedFailClosed={}, held={}, preTakeoverDeferred={}, clearFailures={}, acceptedFrames={}, skippedMissingSnapshot={}, skippedSceneNotReady={}, skippedPresentation={}",
                    reason, attempts.get(), frames, clearedFailClosedFrames.get(), heldFrames.get(),
                    deferredPreTakeoverFrames.get(), failedFailClosedClears.get(), acceptedFrames.get(),
                    skippedMissingSnapshot.get(), skippedSceneNotReady.get(), skippedPresentation.get()
            );
        }
    }

    private static boolean shouldLog(long count) {
        return count <= INITIAL_LOGS || count % LOG_INTERVAL == 0L;
    }

    long acceptedFrames() { return acceptedFrames.get(); }
    long currentWorldAcceptedFrames() { return ownership.acceptedFrameCount(); }
    long failClosedFrames() { return failClosedFrames.get(); }
    long heldFrames() { return heldFrames.get(); }
    long vanillaFallbackFrames() { return vanillaFallbackFrames.get(); }
    long sceneSkips() { return skippedSceneNotReady.get(); }
}
