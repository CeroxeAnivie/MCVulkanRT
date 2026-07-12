package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.bridge.MinecraftBridge;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.diagnostics.MinecraftGpuInteropProbe;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.rt.GuardedRtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.RtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import org.joml.Vector4f;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 管理 renderer 生命周期，但当前阶段不触碰 Minecraft render state。
 *
 * <p>未来 Vulkan RT backend 会持有 native handle、command queue、acceleration
 * structure 和 frame resource。这些资源从第一天起就必须有明确所有权，所以骨架阶段
 * 也使用显式状态机，而不是靠一堆 boolean 标记拼凑生命周期。</p>
 */
public final class RendererCore implements AutoCloseable {
    public static final String RENDER_REPLACEMENT_ENABLED_PROPERTY = "mcvulkanrt.renderReplacement.enabled";
    static final String RENDER_REPLACEMENT_FAIL_CLOSED_PROPERTY =
            "mcvulkanrt.renderReplacement.failClosed.enabled";

    private static final boolean DEFAULT_RENDER_REPLACEMENT_ENABLED = true;
    private static final String VULKAN_CAPABILITY_PROBE_DELAY_FRAMES_PROPERTY =
            "mcvulkanrt.vulkanCapabilityProbe.delayFrames";
    private static final long VULKAN_CAPABILITY_PROBE_DELAY_FRAMES =
            nonNegativeLongProperty(VULKAN_CAPABILITY_PROBE_DELAY_FRAMES_PROPERTY, 0L);
    private static final long INITIAL_RTCORE_UPDATE_LOGS = 8L;
    private static final long RTCORE_UPDATE_LOG_INTERVAL = 256L;
    private static final long INITIAL_RT_FRAME_SNAPSHOT_LOGS = 4L;
    private static final long RT_FRAME_SNAPSHOT_LOG_INTERVAL = 128L;
    private static final long INITIAL_RT_RUNTIME_ACTIVITY_LOGS = 4L;
    private static final long RT_RUNTIME_ACTIVITY_LOG_INTERVAL = 128L;
    private static final long INITIAL_PRESENTATION_LOGS = 4L;
    private static final long PRESENTATION_LOG_INTERVAL = 128L;
    private static final long INITIAL_PIPELINE_STATUS_LOGS = 8L;
    private static final long DEFAULT_PIPELINE_STATUS_LOG_INTERVAL = 120L;
    private static final long DEFAULT_PIPELINE_STATUS_SLOW_FRAME_LOG_INTERVAL = 16L;
    private static final long DEFAULT_SMOKE_PIPELINE_STATUS_SLOW_FRAME_LOG_INTERVAL = 1_000L;
    private static final long FRAME_END_TIMING_SLOW_NANOS = 5_000_000L;
    private static final long GPU_INTEROP_PROBE_FALLBACK_FRAME_ENDS = 180L;
    private static final String DISABLE_VULKAN_CAPABILITY_PROBE_PROPERTY = "mcvulkanrt.disableVulkanRtCapabilityProbe";
    static final String PIPELINE_STATUS_LOG_INTERVAL_PROPERTY =
            "mcvulkanrt.telemetry.pipelineStatusFrameInterval";
    static final String PIPELINE_STATUS_SLOW_FRAME_LOG_INTERVAL_PROPERTY =
            "mcvulkanrt.telemetry.pipelineStatusSlowFrameInterval";
    private static final String VISUAL_OUTPUT_MIN_STABLE_FRAMES_PROPERTY =
            "mcvulkanrt.visualOutput.minStableFrames";
    private static final String VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES_PROPERTY =
            "mcvulkanrt.visualOutput.maxTransientUnreadyFrames";
    private static final int DEFAULT_VISUAL_OUTPUT_MIN_STABLE_FRAMES = 3;
    private static final int DEFAULT_VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES = 2;
    private static final int RT_MESH_BACKFILL_MAX_SECTIONS_PER_FRAME = 256;
    private static final long RT_MESH_BACKFILL_MAX_BYTES_PER_FRAME = 256L * 1024L * 1024L;
    private static final Vector4f RT_STANDBY_CLEAR_COLOR = new Vector4f(92.0F / 255.0F, 148.0F / 255.0F, 224.0F / 255.0F, 1.0F);

    private final AtomicReference<RendererState> state = new AtomicReference<>(RendererState.NEW);
    private final SceneDatabase sceneDatabase = new SceneDatabase();
    private final RendererTelemetry telemetry = new RendererTelemetry(sceneDatabase);
    private final SectionMaterialCache sectionMaterialCache = new SectionMaterialCache();
    private final SectionGeometryCache sectionGeometryCache = SectionGeometryCache.transientProductionStaging();
    private final SectionMeshCache sectionMeshCache = new SectionMeshCache();
    private final RtCore rtCore = GuardedRtCore.production();
    private final RtPresentationBridge presentationBridge = new RtPresentationBridge();
    private final RtTakeoverTelemetry takeoverTelemetry = new RtTakeoverTelemetry();
    private final RtTakeoverFlightRecorder takeoverFlightRecorder = new RtTakeoverFlightRecorder();
    private final FrameEndTiming frameEndTiming = new FrameEndTiming();
    private final FrameEndTimingLogGate frameEndTimingLogGate = new FrameEndTimingLogGate(
            PRESENTATION_LOG_INTERVAL,
            defaultPipelineStatusSlowFrameLogInterval()
    );
    private final PipelineStatusLogGate pipelineStatusLogGate = new PipelineStatusLogGate(
            positiveLongProperty(PIPELINE_STATUS_LOG_INTERVAL_PROPERTY, DEFAULT_PIPELINE_STATUS_LOG_INTERVAL),
            positiveLongProperty(
                    PIPELINE_STATUS_SLOW_FRAME_LOG_INTERVAL_PROPERTY,
                    defaultPipelineStatusSlowFrameLogInterval()
            )
    );
    private final RtForegroundSectionEpoch foregroundSectionEpoch = new RtForegroundSectionEpoch();
    private final AtomicLong rendererViewRevisions = new AtomicLong();
    private final AtomicReference<RendererViewState> latestRendererView =
            new AtomicReference<>(RendererViewState.allResident());
    private final VisualStabilityTracker presentationStability =
            new VisualStabilityTracker(
                    visualOutputMinStableFramesByProperty(),
                    visualOutputMaxTransientUnreadyFramesByProperty()
            );
    private final VisualStabilityTracker renderReplacementStability =
            new VisualStabilityTracker(
                    visualOutputMinStableFramesByProperty(),
                    visualOutputMaxTransientUnreadyFramesByProperty()
            );
    private final RendererUpdateLoop updateLoop = new RendererUpdateLoop(
            sceneDatabase,
            sectionMaterialCache,
            sectionGeometryCache,
            sectionMeshCache
    );
    private final AtomicLong observedFrameEnds = new AtomicLong();
    private final AtomicLong loggedRtCoreFrameUpdates = new AtomicLong();
    private final AtomicLong loggedRtFrameSnapshots = new AtomicLong();
    private final AtomicLong lastLoggedRtFrameSnapshotSequence = new AtomicLong(-1L);
    private final AtomicLong loggedRtRuntimeActivity = new AtomicLong();
    private final AtomicLong lastLoggedRtRuntimeDispatches = new AtomicLong();
    private final AtomicLong lastLoggedRtRuntimePendingPolls = new AtomicLong();
    private final AtomicLong loggedPresentationFrames = new AtomicLong();
    private final AtomicLong lastLoggedPresentationBlits = new AtomicLong();
    private final AtomicLong lastLoggedPresentationFailures = new AtomicLong();
    private final AtomicLong renderReplacementAttempts = new AtomicLong();
    private final AtomicLong renderReplacementFrames = new AtomicLong();
    private final AtomicLong currentWorldRenderReplacementFrames = new AtomicLong();
    private final AtomicLong failClosedRenderReplacementFrames = new AtomicLong();
    private final AtomicLong clearedFailClosedRenderReplacementFrames = new AtomicLong();
    private final AtomicLong heldRenderReplacementFrames = new AtomicLong();
    private final AtomicLong deferredPreTakeoverRenderReplacementFrames = new AtomicLong();
    private final AtomicLong failedFailClosedRenderReplacementClears = new AtomicLong();
    private final AtomicLong vanillaFallbackRenderReplacementFrames = new AtomicLong();
    private final AtomicLong failedSuccessfulRenderReplacementCallbacks = new AtomicLong();
    private final AtomicLong skippedRenderReplacementDisabled = new AtomicLong();
    private final AtomicLong skippedRenderReplacementMissingSnapshot = new AtomicLong();
    private final AtomicLong skippedRenderReplacementSceneNotReady = new AtomicLong();
    private final AtomicLong skippedRenderReplacementPresentation = new AtomicLong();
    private final AtomicLong skippedPresentationSceneNotReady = new AtomicLong();
    private final AtomicLong skippedPostVanillaPresentation = new AtomicLong();
    private final AtomicLong skippedInvalidFrameEndAccepts = new AtomicLong();
    private final AtomicLong loggedSceneGateSkips = new AtomicLong();
    private final AtomicBoolean vulkanCapabilityProbeScheduled = new AtomicBoolean();
    private final AtomicBoolean minecraftGpuInteropProbeLogged = new AtomicBoolean();
    private final AtomicBoolean minecraftGpuInteropFallbackProbeLogged = new AtomicBoolean();
    private final AtomicBoolean openGlExternalMemoryInteropCandidate = new AtomicBoolean();
    private final AtomicBoolean openGlExternalMemoryInteropProbeStarted = new AtomicBoolean();
    private final AtomicBoolean openGlExternalMemoryInteropProbeLogged = new AtomicBoolean();
    private final AtomicBoolean openGlExternalSemaphoreInteropProbeStarted = new AtomicBoolean();
    private final AtomicBoolean openGlExternalSemaphoreInteropProbeLogged = new AtomicBoolean();
    private final AtomicReference<VulkanRtCapabilityProbe.Result> vulkanRtCapability = new AtomicReference<>();
    private final Set<SectionKey> rtMeshBackfillSubmitted = new HashSet<>();
    private volatile MinecraftBridge bridge;
    private volatile Thread vulkanCapabilityProbeThread;

    public void bootstrap(MinecraftBridge bridge) {
        Objects.requireNonNull(bridge, "bridge");
        if (!state.compareAndSet(RendererState.NEW, RendererState.DISCOVERY)) {
            throw new IllegalStateException("Renderer bootstrap called in state " + state.get());
        }
        this.bridge = bridge;
    }

    public void markClientEntrypointReady() {
        state.compareAndSet(RendererState.DISCOVERY, RendererState.READY_FOR_AUDIT);
        maybeStartVulkanCapabilityProbe("clientEntrypointReady");
    }

    public RendererState state() {
        return state.get();
    }

    public SceneDatabase sceneDatabase() {
        return sceneDatabase;
    }

    public RendererTelemetry telemetry() {
        return telemetry;
    }

    public RendererUpdateLoop updateLoop() {
        return updateLoop;
    }

    public RendererUpdateLoop.BacklogSnapshot rendererBacklogSnapshot() {
        return updateLoop.backlogSnapshot();
    }

    public SectionMaterialCache sectionMaterialCache() {
        return sectionMaterialCache;
    }

    public SectionGeometryCache sectionGeometryCache() {
        return sectionGeometryCache;
    }

    public SectionMeshCache sectionMeshCache() {
        return sectionMeshCache;
    }

    public RtCore rtCore() {
        return rtCore;
    }

    public RtPresentationBridge presentationBridge() {
        return presentationBridge;
    }

    public FrameEndTimingSnapshot frameEndTimingSnapshot() {
        return frameEndTiming.snapshot();
    }

    public RtTakeoverTelemetry.Snapshot takeoverTelemetrySnapshot() {
        return takeoverTelemetry.snapshot();
    }

    /** Immutable authoritative section transaction currently required for the first RT front. */
    public Set<SectionKey> bootstrapForegroundSectionKeys() {
        return foregroundSectionEpoch.frozenSectionKeys();
    }

    public long renderReplacementFrames() {
        return renderReplacementFrames.get();
    }

    public long failClosedRenderReplacementFrames() {
        return failClosedRenderReplacementFrames.get();
    }

    public long heldRenderReplacementFrames() {
        return heldRenderReplacementFrames.get();
    }

    public long vanillaFallbackRenderReplacementFrames() {
        return vanillaFallbackRenderReplacementFrames.get();
    }

    public long renderReplacementSceneSkips() {
        return skippedRenderReplacementSceneNotReady.get();
    }

    public boolean hasCommittedRenderReplacementFrame() {
        return renderReplacementHasCommittedFrame();
    }

    public void onObservedWorldChanged() {
        currentWorldRenderReplacementFrames.set(0L);
        presentationStability.resetHard();
        renderReplacementStability.resetHard();
        foregroundSectionEpoch.reset();
        latestRendererView.set(RendererViewState.allResident());
        takeoverTelemetry.beginWorld(rtCore.runtimeActivity().frameDispatches());
        takeoverFlightRecorder.reset();
        rtMeshBackfillSubmitted.clear();
        updateLoop.resetWorldState();
        sceneDatabase.clear();
        sceneDatabase.requestFullResync();
        rtCore.acceptViewState(RendererViewState.allResident());
    }

    public void onObservedFrameStart(boolean tick) {
        telemetry.onFrameStart(tick);
        RendererTelemetry.FrameRateSnapshot frameRate = telemetry.frameRateSnapshot();
        takeoverTelemetry.observeStableActiveFrame(
                currentFrameRate(frameRate),
                frameRate.currentFrameMillis(),
                MinecraftRenderFrameTiming.latest(),
                RenderObservationHooks.completedTakeoverBridgeTelemetrySnapshot(),
                frameEndTiming.snapshot(),
                rtCore.nativeFrameTiming(),
                rtCore.dynamicGenerationState(),
                rtCore.runtimeActivity(),
                rtCore.sceneReadiness(),
                rendererBacklogSnapshot(),
                presentationBridge.summary()
        );
    }

    public void onObservedLoadingScreenState(boolean loadingScreenActive) {
        takeoverTelemetry.observeLoadingScreen(loadingScreenActive);
    }

    public void onObservedLoadingScreenHidden() {
        takeoverTelemetry.observeLoadingHidden();
    }

    public void onObservedLevelFrameState(RendererFrameState frameState) {
        if (frameState != null && frameState.valid()) {
            takeoverTelemetry.observeStage(
                    RtTakeoverTelemetry.Stage.FIRST_FRAME_STATE,
                    "frameSequence=" + frameState.sequence()
                            + ", camera=(" + frameState.cameraX() + ',' + frameState.cameraY() + ',' + frameState.cameraZ() + ')'
            );
        }
        updateLoop.updateFrameState(frameState);
    }

    public void onObservedDynamicScene(DynamicRenderScene dynamicScene) {
        updateLoop.submitDynamicScene(dynamicScene);
    }

    public void onObservedDynamicFrameCollectionStart() {
        updateLoop.beginDynamicFrameCollection();
    }

    public void onObservedDynamicFrameCollectionEnd() {
        updateLoop.endDynamicFrameCollection();
    }

    public void onObservedDynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive) {
        updateLoop.submitDynamicPrimitive(primitive);
    }

    public void onObservedDynamicParticle(DynamicRenderScene.BillboardParticle particle) {
        updateLoop.submitDynamicParticle(particle);
    }

    public void onObservedDynamicBeam(DynamicRenderScene.Beam beam) {
        updateLoop.submitDynamicBeam(beam);
    }

    public void onObservedDynamicWeatherColumn(DynamicRenderScene.WeatherColumn column) {
        updateLoop.submitDynamicWeatherColumn(column);
    }

    public void onObservedDynamicCelestialBody(DynamicRenderScene.CelestialBody body) {
        updateLoop.submitDynamicCelestialBody(body);
    }

    public void onObservedDynamicLight(DynamicRenderScene.SceneLight light) {
        updateLoop.submitDynamicLight(light);
    }

    public void onObservedDynamicEnvironmentState(DynamicRenderScene.EnvironmentState state) {
        updateLoop.submitDynamicEnvironmentState(state);
    }

    public void onObservedDynamicSceneClear() {
        updateLoop.clearDynamicScene();
    }

    public void onObservedVanillaLightmapState(VanillaLightmapState lightmapState) {
        updateLoop.updateVanillaLightmapState(lightmapState);
    }

    public void onObservedLevelRendererEnd(RenderTarget mainRenderTarget) {
        maybeLogMinecraftGpuInteropProbe(mainRenderTarget);
        if (RtPresentationBridge.enabled()) {
            observePostVanillaPresentationGate();
        }
        maybeLogPresentation();
    }

    private void observePostVanillaPresentationGate() {
        RtVisualOutputGate.Decision visualDecision = postVanillaVisualOutputDecision();
        if (visualDecision == null) {
            return;
        }
        skippedPostVanillaPresentation.incrementAndGet();
        maybeLogPresentationGateSkip("presentation", postVanillaPresentationDecision(visualDecision));
    }

    private RtVisualOutputGate.Decision postVanillaVisualOutputDecision() {
        if (RtPresentationBridge.gpuSharedEnabled()) {
            RtCore.SharedFrameState sharedFrameState = rtCore.latestSharedFrameState();
            if (sharedFrameState.available()) {
                return visualOutputDecision("presentation", sharedFrameState, presentationStability);
            }
        }

        RtFrameSnapshot snapshot = rtCore.latestFrameSnapshot();
        if (snapshot == null) {
            return null;
        }
        return visualOutputDecision("presentation", snapshot, presentationStability);
    }

    public boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        return tryReplaceLevelRender(mainRenderTarget, null);
    }

    public boolean tryReplaceLevelRender(RenderTarget mainRenderTarget, Runnable onPresented) {
        renderReplacementAttempts.incrementAndGet();
        if (!renderReplacementEnabled()) {
            skippedRenderReplacementDisabled.incrementAndGet();
            return false;
        }
        RendererFrameState currentFrameState = updateLoop.latestFrameState();
        long expectedFrameStateSequence = currentFrameState.valid() ? currentFrameState.sequence() : -1L;
        RtCore.SharedFrameState sharedFrameState = RtPresentationBridge.gpuSharedEnabled()
                ? rtCore.latestSharedFrameState()
                : RtCore.SharedFrameState.unavailable();
        long sharedFrameSequence = sharedFrameState.frameStateSequence();
        RtFrameSnapshot snapshot = sharedFrameSequence >= 0L ? null : rtCore.latestFrameSnapshot();
        long flightEvent = beginTakeoverFlightEvent(currentFrameState, sharedFrameState, snapshot);
        if (sharedFrameSequence < 0L && snapshot == null) {
            skippedRenderReplacementMissingSnapshot.incrementAndGet();
            return finishTakeoverFlightEvent(flightEvent, "rejectMissingSource", rejectRenderReplacementFrame(
                    mainRenderTarget,
                    RtPresentationBridge.gpuSharedEnabled() ? "missingSharedFrame" : "missingSnapshot"
            ), RtPresentationBridge.gpuSharedEnabled() ? "missingSharedFrame" : "missingSnapshot");
        }
        RtVisualOutputGate.Decision visualDecision = sharedFrameSequence >= 0L
                ? visualOutputDecision("renderReplacement", sharedFrameState, renderReplacementStability)
                : visualOutputDecision("renderReplacement", snapshot, renderReplacementStability);
        takeoverFlightRecorder.recordVisualDecision(flightEvent, visualDecision);
        if (sharedFrameSequence >= 0L && !visualDecision.accepted()) {
            takeoverFlightRecorder.recordForegroundDiagnostic(
                    flightEvent,
                    foregroundSectionEpoch.committedFrontDiagnostic(),
                    rtCore.nativeTerrainOwnership()
            );
        }
        if (!renderReplacementDecisionAllowsPresentation(visualDecision)) {
            skippedRenderReplacementSceneNotReady.incrementAndGet();
            maybeLogPresentationGateSkip("renderReplacement", visualDecision);
            if (tryRefreshRenderReplacementWithFreshSharedFrame(
                    mainRenderTarget,
                    sharedFrameState,
                    expectedFrameStateSequence,
                    visualDecision,
                    onPresented,
                    flightEvent
            )) {
                return finishTakeoverFlightEvent(flightEvent, "refreshFreshSharedFrame", true, visualDecision.reason());
            }
            return finishTakeoverFlightEvent(
                    flightEvent,
                    "rejectVisualGate",
                    rejectRenderReplacementFrame(mainRenderTarget, visualDecision.reason()),
                    visualDecision.reason()
            );
        }
        if (!presentationBridge.present(
                mainRenderTarget,
                sharedFrameSequence >= 0L ? null : snapshot,
                rtCore,
                expectedFrameStateSequence,
                true
        )) {
            skippedRenderReplacementPresentation.incrementAndGet();
            maybeLogPresentation();
            return finishTakeoverFlightEvent(
                    flightEvent,
                    "rejectPresentationFailure",
                    rejectRenderReplacementFrame(mainRenderTarget, "presentationFailed"),
                    "presentationFailed"
            );
        }
        renderReplacementFrames.incrementAndGet();
        currentWorldRenderReplacementFrames.incrementAndGet();
        takeoverTelemetry.observeCompleteRtFrame();
        takeoverTelemetry.observePresentedAndActive();
        if (sharedFrameState.available()) {
            foregroundSectionEpoch.commitPresentedFrame(
                    currentFrameState,
                    sectionMeshCache,
                    sharedFrameState
            );
        }
        runSuccessfulRenderReplacementCallback(onPresented);
        RtFirstFrontCausalityRecorder.dumpOnce("presentFreshFrame", sharedFrameSequence);
        maybeLogPresentation();
        maybeLogRenderReplacementFrame();
        return finishTakeoverFlightEvent(flightEvent, "presentFreshFrame", true, visualDecision.reason());
    }

    private boolean tryRefreshRenderReplacementWithFreshSharedFrame(
            RenderTarget mainRenderTarget,
            RtCore.SharedFrameState sharedFrameState,
            long expectedFrameStateSequence,
            RtVisualOutputGate.Decision visualDecision,
            Runnable onPresented,
            long flightEvent
    ) {
        RtScenePresentationGate.Decision completedFrameDecision = foregroundSectionEpoch.evaluateCompletedFrame(
                updateLoop.latestFrameState(),
                sectionMeshCache,
                sharedFrameState,
                rtCore.sceneReadiness()
        );
        boolean completedForegroundCompatible = completedFrameDecision.accepted()
                && RtForegroundSectionEpoch.READY_REASON.equals(completedFrameDecision.reason());
        boolean refreshAllowed = renderReplacementAllowsFreshSharedRefresh(
                visualDecision,
                sharedFrameState.frameStateSequence(),
                expectedFrameStateSequence,
                renderReplacementHasCommittedFrame(),
                completedForegroundCompatible
        );
        takeoverFlightRecorder.recordRefreshDecision(
                flightEvent,
                completedFrameDecision,
                completedForegroundCompatible,
                refreshAllowed
        );
        if (!refreshAllowed) {
            return false;
        }
        if (!presentationBridge.present(
                mainRenderTarget,
                null,
                rtCore,
                expectedFrameStateSequence,
                true,
                sharedFrameState.frameStateSequence()
        )) {
            skippedRenderReplacementPresentation.incrementAndGet();
            maybeLogPresentation();
            return false;
        }
        renderReplacementFrames.incrementAndGet();
        currentWorldRenderReplacementFrames.incrementAndGet();
        takeoverTelemetry.observeCompleteRtFrame();
        takeoverTelemetry.observePresentedAndActive();
        foregroundSectionEpoch.commitPresentedFrame(
                updateLoop.latestFrameState(),
                sectionMeshCache,
                sharedFrameState
        );
        runSuccessfulRenderReplacementCallback(onPresented);
        RtFirstFrontCausalityRecorder.dumpOnce(
                "refreshFreshSharedFrame",
                sharedFrameState.frameStateSequence()
        );
        maybeLogPresentation();
        maybeLogRenderReplacementFrame();
        return true;
    }

    private boolean finishTakeoverFlightEvent(long flightEvent, String action, boolean success, String resultReason) {
        if (flightEvent >= 0L) {
            takeoverFlightRecorder.finish(flightEvent, action, success, resultReason, presentationBridge.summary());
        }
        return success;
    }

    private long beginTakeoverFlightEvent(
            RendererFrameState currentFrameState,
            RtCore.SharedFrameState sharedFrameState,
            RtFrameSnapshot snapshot
    ) {
        if (!takeoverFlightRecorder.enabled()) {
            return -1L;
        }
        return takeoverFlightRecorder.begin(
                currentFrameState,
                sharedFrameState,
                snapshot,
                renderReplacementHasCommittedFrame(),
                currentWorldRenderReplacementFrames.get(),
                MinecraftRenderFrameTiming.latest(),
                RenderObservationHooks.takeoverBridgeTelemetrySnapshot(),
                rtCore.sceneReadiness(),
                rendererBacklogSnapshot(),
                rtCore.nativeFrameTiming(),
                rtCore.nativeDispatchDecision(),
                rtCore.dynamicGenerationState(),
                rtCore.runtimeActivity(),
                presentationBridge.summary()
        );
    }

    private boolean rejectRenderReplacementFrame(RenderTarget mainRenderTarget, String reason) {
        if (renderReplacementHasCommittedFrame()) {
            RendererFrameState currentFrameState = updateLoop.latestFrameState();
            long expectedFrameStateSequence = currentFrameState.valid() ? currentFrameState.sequence() : -1L;
            if (presentationBridge.presentVisualHoldFrame(mainRenderTarget, rtCore, expectedFrameStateSequence)) {
                heldRenderReplacementFrames.incrementAndGet();
                maybeLogRenderReplacementHeld(reason);
                return true;
            }
        }
        /*
         * Before the first committed RT front exists, clearing the main target
         * converts a correct fail-closed policy into a user-visible blue/blank
         * interval after Minecraft releases LevelLoadingScreen. Keep the last
         * opaque loading-screen image as a bootstrap cover while vanilla world
         * rendering remains cancelled. Once RT owns a committed front, all
         * transient rejects continue through the RT-only visual hold path.
         */
        deferredPreTakeoverRenderReplacementFrames.incrementAndGet();
        maybeLogRenderReplacementPreTakeoverDeferred(reason);
        return false;
    }

    private boolean renderReplacementHasCommittedFrame() {
        return renderReplacementHasCommittedFrame(currentWorldRenderReplacementFrames.get(), false);
    }

    public boolean renderReplacementOwnsWorldTail() {
        return renderReplacementOwnsWorldTail(
                renderReplacementEnabled(),
                currentWorldRenderReplacementFrames.get(),
                false
        );
    }

    static boolean renderReplacementHasCommittedFrame(
            long acceptedReplacementFrames,
            boolean presentationBridgeHasPresentedFrame
    ) {
        if (acceptedReplacementFrames < 0L) {
            throw new IllegalArgumentException("acceptedReplacementFrames must not be negative");
        }
        return acceptedReplacementFrames > 0L || presentationBridgeHasPresentedFrame;
    }

    static boolean renderReplacementOwnsWorldTail(
            boolean renderReplacementEnabled,
            long acceptedReplacementFrames,
            boolean presentationBridgeHasPresentedFrame
    ) {
        return renderReplacementEnabled
                && renderReplacementHasCommittedFrame(acceptedReplacementFrames, presentationBridgeHasPresentedFrame);
    }

    private boolean failClosedRenderReplacementFrame(RenderTarget mainRenderTarget, String reason) {
        failClosedRenderReplacementFrames.incrementAndGet();
        clearFailClosedRenderReplacementTarget(mainRenderTarget);
        maybeLogRenderReplacementFailClosed(reason);
        return true;
    }

    private void clearFailClosedRenderReplacementTarget(RenderTarget mainRenderTarget) {
        if (mainRenderTarget == null || mainRenderTarget.getColorTexture() == null) {
            return;
        }
        if (!RenderSystem.isOnRenderThread()) {
            failedFailClosedRenderReplacementClears.incrementAndGet();
            return;
        }
        try {
            if (mainRenderTarget.useDepth && mainRenderTarget.getDepthTexture() != null) {
                RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
                        mainRenderTarget.getColorTexture(),
                        RT_STANDBY_CLEAR_COLOR,
                        mainRenderTarget.getDepthTexture(),
                        RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE
                );
            } else {
                RenderSystem.getDevice().createCommandEncoder().clearColorTexture(
                        mainRenderTarget.getColorTexture(),
                        RT_STANDBY_CLEAR_COLOR
                );
            }
            clearedFailClosedRenderReplacementFrames.incrementAndGet();
        } catch (RuntimeException | LinkageError ex) {
            long failures = failedFailClosedRenderReplacementClears.incrementAndGet();
            if (failures <= INITIAL_PRESENTATION_LOGS || failures % PRESENTATION_LOG_INTERVAL == 0L) {
                MCVulkanRT.LOGGER.warn(
                        "rt render replacement fail-closed clear failed: failures={}, target={}x{}",
                        failures,
                        mainRenderTarget.width,
                        mainRenderTarget.height,
                        ex
                );
            }
        }
    }

    private void runSuccessfulRenderReplacementCallback(Runnable onPresented) {
        if (onPresented == null) {
            return;
        }
        try {
            onPresented.run();
        } catch (RuntimeException | LinkageError ex) {
            long failures = failedSuccessfulRenderReplacementCallbacks.incrementAndGet();
            if (failures <= INITIAL_PRESENTATION_LOGS || failures % PRESENTATION_LOG_INTERVAL == 0L) {
                MCVulkanRT.LOGGER.warn("rt render replacement post-present callback failed: failures={}", failures, ex);
            }
        }
    }

    public void onObservedFrameEnd() {
        long totalStart = System.nanoTime();
        long stageStart = totalStart;
        telemetry.onFrameEnd();
        frameEndTiming.telemetry.record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        RendererFrameUpdate update = updateLoop.drainFrameUpdates(!renderReplacementHasCommittedFrame());
        observeTakeoverUpdateStages(update);
        publishBootstrapGenerationBeforeNativeAccept(update);
        frameEndTiming.drain.record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        boolean rtReadyForUpdate = rtCore.state() == RtCore.State.READY_FOR_SCENE_UPDATES;
        boolean acceptedFrameUpdate = shouldAcceptFrameUpdate(update);
        if (acceptedFrameUpdate) {
            takeoverTelemetry.observeStage(
                    RtTakeoverTelemetry.Stage.FIRST_NATIVE_ACCEPT,
                    "frameSequence=" + update.frameState().sequence()
                            + ", sectionMeshes=" + update.commitPlan().sectionMeshCount()
                            + ", triangles=" + update.commitPlan().sectionTriangles()
            );
            rtCore.acceptFrameUpdate(update);
        } else {
            skippedInvalidFrameEndAccepts.incrementAndGet();
        }
        frameEndTiming.acceptCore.record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        if (rtReadyForUpdate && acceptedFrameUpdate) {
            rememberRtSubmittedFrameUpdate(update);
        }
        frameEndTiming.remember.record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        boolean logRtCoreUpdate = shouldLogRtCoreFrameUpdate(update);
        frameEndTiming.logGate.record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        RendererFrameUpdate backfillUpdate = maybeSubmitRtMeshBackfill(update);
        if (backfillUpdate != null) {
            logRtCoreUpdate |= shouldLogRtCoreFrameUpdate(backfillUpdate);
        }
        frameEndTiming.backfill.record(System.nanoTime() - stageStart);

        stageStart = System.nanoTime();
        if (logRtCoreUpdate) {
            MCVulkanRT.LOGGER.info("rtcore frame update accepted: {}", rtCore.summary().asLogFragment());
        }
        long frameEnds = observedFrameEnds.incrementAndGet();
        maybeLogRtRuntimeActivity(frameEnds);
        takeoverTelemetry.observeTrace(rtCore.runtimeActivity().frameDispatches());
        maybeLogRtFrameSnapshot();
        maybeRunOpenGlExternalMemoryInteropProbe();
        maybeLogMinecraftGpuInteropFallbackProbe(frameEnds);
        maybeStartDeferredVulkanCapabilityProbe(frameEnds);
        frameEndTiming.diagnostics.record(System.nanoTime() - stageStart);

        long totalNanos = System.nanoTime() - totalStart;
        frameEndTiming.total.record(totalNanos);
        maybeLogFrameEndTiming(frameEnds, totalNanos);
        maybeLogPipelineStatus(frameEnds);
    }

    public void onObservedTerrainFramePreparation(
            int renderDistanceSections,
            boolean loadingScreenActive,
            Set<ChunkKey> pendingBridgeChunkKeys,
            Set<SectionKey> pendingBridgeSectionKeys
    ) {
        if (renderDistanceSections <= 0) {
            throw new IllegalArgumentException("renderDistanceSections must be positive");
        }
        takeoverTelemetry.observeStage(
                RtTakeoverTelemetry.Stage.FIRST_TERRAIN_PREPARE,
                "loading=" + loadingScreenActive
                        + ", pendingChunks=" + pendingBridgeChunkKeys.size()
                        + ", pendingSections=" + pendingBridgeSectionKeys.size()
        );
        updateLoop.updatePendingBridgeChunkKeys(pendingBridgeChunkKeys);
        foregroundSectionEpoch.observeBridgeTerrainBacklog(
                updateLoop.latestFrameState(),
                renderDistanceSections,
                pendingBridgeChunkKeys,
                pendingBridgeSectionKeys
        );
        /*
         * Minecraft can retain LevelLoadingScreen while it completes its own
         * player-section bookkeeping. A committed RT front is already safe to
         * present, so never drain the bootstrap path merely because that UI is
         * still visible. Frame-end owns the bounded, coalesced steady-state drain.
         */
        if (!bootstrapTerrainPreparationRequired(renderReplacementHasCommittedFrame())) {
            updateLoop.updateForegroundSectionKeys(Set.of());
            return;
        }
        foregroundSectionEpoch.observeLoadingFrame(
                updateLoop.latestFrameState(),
                sectionMeshCache,
                renderDistanceSections,
                loadingScreenActive,
                updateLoop.snapshotPendingTerrainSectionKeys()
        );
        takeoverTelemetry.observeForegroundEpoch(
                latestRendererView.get().revision(),
                foregroundSectionEpoch.frozenSectionKeys()
        );
        updateLoop.updateForegroundSectionKeys(
                foregroundSectionEpoch.bootstrapPrioritySectionKeys(!renderReplacementHasCommittedFrame())
        );
        RendererFrameUpdate update = updateLoop.drainFrameUpdates(!renderReplacementHasCommittedFrame());
        observeTakeoverUpdateStages(update);
        publishBootstrapGenerationBeforeNativeAccept(update);
        boolean rtReadyForUpdate = rtCore.state() == RtCore.State.READY_FOR_SCENE_UPDATES;
        boolean acceptedFrameUpdate = shouldAcceptFrameUpdate(update);
        if (acceptedFrameUpdate) {
            takeoverTelemetry.observeStage(
                    RtTakeoverTelemetry.Stage.FIRST_NATIVE_ACCEPT,
                    "frameSequence=" + update.frameState().sequence()
                            + ", sectionMeshes=" + update.commitPlan().sectionMeshCount()
                            + ", triangles=" + update.commitPlan().sectionTriangles()
            );
            rtCore.acceptFrameUpdate(update);
        }
        if (rtReadyForUpdate && acceptedFrameUpdate) {
            rememberRtSubmittedFrameUpdate(update);
        }
        maybeSubmitRtMeshBackfill(update);
        acceptRtBootstrapViewIfRequired();
        takeoverTelemetry.observeTrace(rtCore.runtimeActivity().frameDispatches());
    }

    /**
     * Performs one bounded, non-waiting bootstrap advancement. Calls are placed
     * around existing vanilla render work so CPU meshing, Vulkan AS builds and
     * frame dispatch overlap useful work instead of being deferred by one whole
     * Minecraft frame at every asynchronous boundary.
     */
    public void onObservedRtBootstrapPump() {
        if (!renderReplacementEnabled() || renderReplacementHasCommittedFrame()) {
            return;
        }
        RendererFrameUpdate update = updateLoop.drainFrameUpdates(true);
        RtTakeoverTimeline.logEdgeOnce(
                "bootstrapPump:" + update.frameState().sequence()
                        + ":" + update.commitPlan().sectionMeshCount()
                        + ":" + update.backlogSnapshot().completedCpuBuildsWaiting(),
                "bootstrapPump",
                "frameSequence=" + update.frameState().sequence()
                        + ", sectionMeshes=" + update.commitPlan().sectionMeshCount()
                        + ", pendingCpuBuilds=" + update.backlogSnapshot().pendingCpuBuilds()
                        + ", completedCpuBuildsWaiting=" + update.backlogSnapshot().completedCpuBuildsWaiting()
        );
        observeTakeoverUpdateStages(update);
        publishBootstrapGenerationBeforeNativeAccept(update);
        boolean rtReadyForUpdate = rtCore.state() == RtCore.State.READY_FOR_SCENE_UPDATES;
        boolean acceptedFrameUpdate = shouldAcceptFrameUpdate(update);
        if (acceptedFrameUpdate) {
            takeoverTelemetry.observeStage(
                    RtTakeoverTelemetry.Stage.FIRST_NATIVE_ACCEPT,
                    "frameSequence=" + update.frameState().sequence()
                            + ", sectionMeshes=" + update.commitPlan().sectionMeshCount()
                            + ", triangles=" + update.commitPlan().sectionTriangles()
            );
            rtCore.acceptFrameUpdate(update);
        }
        if (rtReadyForUpdate && acceptedFrameUpdate) {
            rememberRtSubmittedFrameUpdate(update);
        }
        maybeSubmitRtMeshBackfill(update);
        acceptRtBootstrapViewIfRequired();
        takeoverTelemetry.observeTrace(rtCore.runtimeActivity().frameDispatches());
    }

    private void observeTakeoverUpdateStages(RendererFrameUpdate update) {
        if (update != null && update.commitPlan().sectionMeshCount() > 0) {
            takeoverTelemetry.observeStage(
                    RtTakeoverTelemetry.Stage.FIRST_CPU_MESH_UPDATE,
                    "frameSequence=" + update.frameState().sequence()
                            + ", sectionMeshes=" + update.commitPlan().sectionMeshCount()
                            + ", triangles=" + update.commitPlan().sectionTriangles()
                            + ", pendingCpuBuilds=" + update.backlogSnapshot().pendingCpuBuilds()
                            + ", completedWaiting=" + update.backlogSnapshot().completedCpuBuildsWaiting()
            );
        }
    }

    private void publishBootstrapGenerationBeforeNativeAccept(RendererFrameUpdate update) {
        if (renderReplacementHasCommittedFrame() || update == null || !update.frameState().valid()) {
            return;
        }
        updateLoop.maybeDumpFirstFrontCpuFlightRecorder(foregroundSectionEpoch.frozenSectionKeys());
        java.util.LinkedHashSet<SectionKey> completedRenderableSectionKeys = new java.util.LinkedHashSet<>();
        for (var mesh : update.commitPlan().sectionMeshes().values()) {
            if (mesh.triangleCount() > 0) {
                completedRenderableSectionKeys.add(mesh.key());
            }
        }
        if (!foregroundSectionEpoch.observeCompletedBootstrapGeneration(
                update.frameState(),
                update.commitPlan().sectionContentRevisions(),
                Set.copyOf(completedRenderableSectionKeys),
                updateLoop.snapshotPendingTerrainSectionRevisions()
        )) {
            Map<SectionKey, Long> completedRevisions = new java.util.LinkedHashMap<>();
            for (SectionKey key : completedRenderableSectionKeys) {
                Long revision = update.commitPlan().sectionContentRevisions().get(key);
                if (revision != null) {
                    completedRevisions.put(key, revision);
                }
            }
            if (!completedRevisions.isEmpty()) {
                RendererUpdateLoop.PendingTerrainProvenance provenance =
                        updateLoop.pendingTerrainProvenance(Map.copyOf(completedRevisions));
                RtTakeoverTimeline.logEdgeOnce(
                        "bootstrapRejectProvenance:" + provenance.signature(),
                        "bootstrapRejectProvenance",
                        provenance.asLogFragment()
                );
            }
            return;
        }
        takeoverTelemetry.observeForegroundEpoch(
                latestRendererView.get().revision(),
                foregroundSectionEpoch.frozenSectionKeys()
        );
        updateLoop.updateForegroundSectionKeys(
                foregroundSectionEpoch.bootstrapPrioritySectionKeys(!renderReplacementHasCommittedFrame())
        );
        acceptRtBootstrapViewIfRequired();
    }

    public void onObservedVisibleSections(
            List<SectionKey> visibleSectionKeys,
            List<SectionKey> drawableSectionKeys
    ) {
        Objects.requireNonNull(visibleSectionKeys, "visibleSectionKeys");
        Objects.requireNonNull(drawableSectionKeys, "drawableSectionKeys");
        RendererViewState previous = latestRendererView.get();
        RendererViewState candidate = RendererViewState.minecraft(
                previous.revision(),
                updateLoop.latestFrameState(),
                visibleSectionKeys
        );
        if (!previous.authoritative()
                || previous.cameraValid() != candidate.cameraValid()
                || previous.cameraSectionX() != candidate.cameraSectionX()
                || previous.cameraSectionY() != candidate.cameraSectionY()
                || previous.cameraSectionZ() != candidate.cameraSectionZ()
                || !previous.visibleSectionKeys().equals(candidate.visibleSectionKeys())) {
            RendererViewState next = RendererViewState.minecraft(
                    rendererViewRevisions.incrementAndGet(),
                    updateLoop.latestFrameState(),
                    candidate.visibleSectionKeys()
            );
            latestRendererView.set(next);
        }
        Set<SectionKey> renderableSections = sectionMeshCache.snapshotKnownRenderableSections().sectionKeys();
        int renderableIntersection = 0;
        for (SectionKey visibleSectionKey : visibleSectionKeys) {
            if (renderableSections.contains(visibleSectionKey)) {
                renderableIntersection++;
            }
        }
        RtTakeoverTimeline.logEdgeOnce(
                "mcVisible:" + latestRendererView.get().revision(),
                "mcVisibleArrived",
                "viewRevision=" + latestRendererView.get().revision()
                        + ", visibleSections=" + visibleSectionKeys.size()
                        + ", drawableSections=" + drawableSectionKeys.size()
                        + ", renderableSections=" + renderableSections.size()
                        + ", renderableIntersection=" + renderableIntersection
                        + ", frozenSections=" + foregroundSectionEpoch.frozenSectionKeys().size()
        );
        foregroundSectionEpoch.observeVisibleSections(
                updateLoop.latestFrameState(),
                visibleSectionKeys,
                drawableSectionKeys
        );
        foregroundSectionEpoch.refreshLoadingForegroundTransaction(
                updateLoop.latestFrameState(),
                sectionMeshCache
        );
        takeoverTelemetry.observeForegroundEpoch(
                latestRendererView.get().revision(),
                foregroundSectionEpoch.frozenSectionKeys()
        );
        /*
         * LevelExtractor has just published the complete frustum. Keep the
         * whole view at the head of the CPU build queue while the first world
         * front is pending, including sections vanilla has not compiled yet.
         * Vanilla compilation is not a readiness dependency of the replacement
         * renderer: RT builds its own geometry from these published chunk
         * snapshots and requires complete shared-frame coverage before release.
         */
        updateLoop.updateForegroundSectionKeys(
                foregroundSectionEpoch.bootstrapPrioritySectionKeys(!renderReplacementHasCommittedFrame())
        );
        acceptRtBootstrapViewIfRequired();
    }

    private void acceptRtBootstrapViewIfRequired() {
        RendererViewState currentView = latestRendererView.get();
        Set<SectionKey> frontSections = foregroundSectionEpoch.nativeFrontSectionKeys();
        /*
         * Do not leak Minecraft's continuously growing drawable frustum into
         * the native authoritative view after RT has presented a front. That
         * makes RtSectionBlasCache reinterpret successor streaming as missing
         * first-front work and turns a usable bound TLAS into an unbounded
         * bootstrap target. The committed epoch is the owner of the current
         * descriptor/TLAS generation; successor meshes still flow through the
         * normal update queue and can replace it only when complete.
         */
        rtCore.acceptViewState(nativeFrontView(currentView, updateLoop.latestFrameState(), frontSections));
    }

    static RendererViewState nativeFrontView(
            RendererViewState minecraftView,
            RendererFrameState frameState,
            Set<SectionKey> frontSectionKeys
    ) {
        Objects.requireNonNull(minecraftView, "minecraftView");
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(frontSectionKeys, "frontSectionKeys");
        return frontSectionKeys.isEmpty()
                ? minecraftView
                : RendererViewState.minecraft(
                        minecraftView.revision(),
                        frameState,
                        List.copyOf(frontSectionKeys)
                );
    }

    /**
     * Bootstrap preparation may create the first complete front only. Once that
     * front exists, terrain convergence is steady-state streaming and must stay
     * on the frame-end budget even if Minecraft still displays its loading UI.
     */
    static boolean bootstrapTerrainPreparationRequired(boolean committedReplacementFrame) {
        return !committedReplacementFrame;
    }

    private static boolean shouldAcceptFrameUpdate(RendererFrameUpdate update) {
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (commitPlan.hasTerrainWork()
                || commitPlan.dynamicTlasGeometryContent()
                || update.backlogSnapshot().hasPendingRendererWork()) {
            return true;
        }
        if (!update.frameState().valid() && !commitPlan.dynamicSceneUpdate()) {
            return false;
        }
        return true;
    }

    private void maybeLogFrameEndTiming(long frameEnds, long totalNanos) {
        FrameEndTimingLogGate.Decision decision = frameEndTimingLogGate.evaluate(
                frameEnds,
                totalNanos >= FRAME_END_TIMING_SLOW_NANOS
        );
        if (!decision.shouldLog()) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt frame-end timing: reason={}, slowFrameSamples={}, {}",
                decision.reason(),
                decision.slowFrameSamples(),
                frameEndTiming.snapshot().asLogFragment()
        );
    }

    private RendererFrameUpdate maybeSubmitRtMeshBackfill(RendererFrameUpdate baseUpdate) {
        if (rtCore.state() != RtCore.State.READY_FOR_SCENE_UPDATES) {
            rtMeshBackfillSubmitted.clear();
            return null;
        }

        RendererUpdateLoop.BacklogSnapshot backlog = baseUpdate.backlogSnapshot();
        RtSceneReadiness readiness = rtCore.sceneReadiness();
        boolean coverageGap = shouldSubmitRtMeshBackfill(backlog, readiness);
        if (!coverageGap) {
            return null;
        }

        SectionMeshCache.BackfillBatch backfill = sectionMeshCache.snapshotRenderableBackfill(
                rtMeshBackfillSubmitted,
                activeRtBuildSectionKeys(),
                RT_MESH_BACKFILL_MAX_SECTIONS_PER_FRAME,
                RT_MESH_BACKFILL_MAX_BYTES_PER_FRAME
        );
        if (backfill.isEmpty()) {
            return null;
        }

        RendererFrameUpdate backfillUpdate = RendererFrameUpdate.rtMeshBackfill(
                backfill,
                baseUpdate.frameState(),
                backlog
        );
        rtCore.acceptFrameUpdate(backfillUpdate);
        if (rtCore.state() == RtCore.State.READY_FOR_SCENE_UPDATES) {
            rememberRtSubmittedFrameUpdate(backfillUpdate);
        }
        return backfillUpdate;
    }

    static boolean shouldSubmitRtMeshBackfill(
            RendererUpdateLoop.BacklogSnapshot backlog,
            RtSceneReadiness readiness
    ) {
        Objects.requireNonNull(backlog, "backlog");
        Objects.requireNonNull(readiness, "readiness");
        /*
         * Treat RT builds already queued in the native backend as coverage for
         * this decision. Scanning the whole retained mesh cache while those
         * builds are in flight duplicates normal streaming work and was showing
         * up as multi-millisecond render-thread backfill cost.
         */
        return backlog.hasUnaccountedRtCoverageGap(
                readiness.builtSectionInstances(),
                readiness.pendingRtSectionBuilds()
        );
    }

    private Set<SectionKey> activeRtBuildSectionKeys() {
        RendererViewState viewState = latestRendererView.get();
        if (!viewState.authoritative() || viewState.visibleSectionKeys().isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(viewState.visibleSectionKeys());
    }

    private void rememberRtSubmittedFrameUpdate(RendererFrameUpdate update) {
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (!commitPlan.hasTerrainWork()) {
            return;
        }
        if (commitPlan.fullResyncRequested()) {
            rtMeshBackfillSubmitted.clear();
        }
        rtMeshBackfillSubmitted.removeAll(commitPlan.removedSections());
        for (var mesh : commitPlan.sectionMeshes().values()) {
            if (mesh.triangleCount() > 0) {
                rtMeshBackfillSubmitted.add(mesh.key());
            } else {
                rtMeshBackfillSubmitted.remove(mesh.key());
            }
        }
    }

    private void maybeLogMinecraftGpuInteropProbe(RenderTarget mainRenderTarget) {
        if (mainRenderTarget == null) {
            return;
        }
        if (!minecraftGpuInteropProbeLogged.compareAndSet(false, true)) {
            return;
        }
        MinecraftGpuInteropProbe.Result result = MinecraftGpuInteropProbe.capture(mainRenderTarget);
        MCVulkanRT.LOGGER.info("minecraft gpu interop probe: {}", result.summary());
        maybeRunOpenGlExternalMemoryInteropProbe(result);
    }

    private void maybeLogMinecraftGpuInteropFallbackProbe(long frameEnds) {
        if (frameEnds < GPU_INTEROP_PROBE_FALLBACK_FRAME_ENDS || minecraftGpuInteropProbeLogged.get()) {
            return;
        }
        if (!minecraftGpuInteropFallbackProbeLogged.compareAndSet(false, true)) {
            return;
        }
        if (minecraftGpuInteropProbeLogged.compareAndSet(false, true)) {
            MinecraftGpuInteropProbe.Result result = MinecraftGpuInteropProbe.capture();
            MCVulkanRT.LOGGER.info("minecraft gpu interop probe: {}", result.summary());
            maybeRunOpenGlExternalMemoryInteropProbe(result);
        }
    }

    private void maybeRunOpenGlExternalMemoryInteropProbe(MinecraftGpuInteropProbe.Result gpuInterop) {
        if (gpuInterop == null || !gpuInterop.presentationPath().openGlExternalMemoryCandidate()) {
            return;
        }
        openGlExternalMemoryInteropCandidate.set(true);
        maybeRunOpenGlExternalMemoryInteropProbe();
    }

    private void maybeRunOpenGlExternalMemoryInteropProbe() {
        if (!openGlExternalMemoryInteropCandidate.get()) {
            return;
        }
        if (rtCore.state() != RtCore.State.READY_FOR_SCENE_UPDATES) {
            return;
        }
        if (openGlExternalMemoryInteropProbeStarted.compareAndSet(false, true)) {
            RtCore.OpenGlExternalMemoryInteropProbe result = rtCore.probeOpenGlExternalMemoryInterop();
            if (openGlExternalMemoryInteropProbeLogged.compareAndSet(false, true)) {
                MCVulkanRT.LOGGER.info("opengl external memory interop probe: {}", result.asLogFragment());
            }
        }
        if (openGlExternalSemaphoreInteropProbeStarted.compareAndSet(false, true)) {
            RtCore.OpenGlExternalSemaphoreInteropProbe result = rtCore.probeOpenGlExternalSemaphoreInterop();
            if (openGlExternalSemaphoreInteropProbeLogged.compareAndSet(false, true)) {
                MCVulkanRT.LOGGER.info("opengl external semaphore interop probe: {}", result.asLogFragment());
            }
        }
    }

    public MinecraftBridge bridge() {
        MinecraftBridge current = bridge;
        if (current == null) {
            throw new IllegalStateException("Renderer bridge is not initialized");
        }
        return current;
    }

    public VulkanRtCapabilityProbe.Result vulkanRtCapability() {
        return vulkanRtCapability.get();
    }

    private void maybeStartDeferredVulkanCapabilityProbe(long frameEnds) {
        if (frameEnds < VULKAN_CAPABILITY_PROBE_DELAY_FRAMES) {
            return;
        }
        maybeStartVulkanCapabilityProbe("frameEndDelaySatisfied");
    }

    private void maybeStartVulkanCapabilityProbe(String reason) {
        if (Boolean.getBoolean(DISABLE_VULKAN_CAPABILITY_PROBE_PROPERTY)) {
            return;
        }
        if (state.get() != RendererState.READY_FOR_AUDIT) {
            return;
        }
        if (!vulkanCapabilityProbeScheduled.compareAndSet(false, true)) {
            return;
        }
        if (!state.compareAndSet(RendererState.READY_FOR_AUDIT, RendererState.VULKAN_CAPABILITY_PROBE)) {
            vulkanCapabilityProbeScheduled.set(false);
            return;
        }

        Thread probeThread = new Thread(this::runVulkanCapabilityProbe, "MCVulkanRT-VulkanCapabilityProbe");
        probeThread.setDaemon(true);
        probeThread.setPriority(Thread.NORM_PRIORITY);
        vulkanCapabilityProbeThread = probeThread;
        MCVulkanRT.LOGGER.info(
                "vulkan rt capability probe scheduled: reason={}, delayFrames={}",
                reason,
                VULKAN_CAPABILITY_PROBE_DELAY_FRAMES
        );
        probeThread.start();
    }

    private void runVulkanCapabilityProbe() {
        VulkanRtCapabilityProbe.Result result = VulkanRtCapabilityProbe.capture();
        vulkanRtCapability.set(result);
        rtCore.acceptCapability(result);

        RendererState nextState = switch (rtCore.state()) {
            case READY_FOR_SCENE_UPDATES -> RendererState.VULKAN_RT_CAPABLE;
            case DISABLED_BACKEND_FAILURE -> RendererState.DISABLED_BACKEND_FAILURE;
            default -> RendererState.DISABLED_UNSUPPORTED;
        };
        if (state.compareAndSet(RendererState.VULKAN_CAPABILITY_PROBE, nextState)) {
            MCVulkanRT.LOGGER.info("deferred Vulkan RT capability probe completed: state={}, {}, {}", nextState, result.summary(), rtCore.summary().asLogFragment());
        } else if (state.get() != RendererState.CLOSED) {
            MCVulkanRT.LOGGER.info("deferred Vulkan RT capability probe completed after state transition: state={}, {}, {}", state.get(), result.summary(), rtCore.summary().asLogFragment());
        }
    }

    private boolean shouldLogRtCoreFrameUpdate(RendererFrameUpdate update) {
        if (rtCore.state() != RtCore.State.READY_FOR_SCENE_UPDATES) {
            return false;
        }
        if (!update.hasChanges()) {
            long nextFrameEnd = observedFrameEnds.get() + 1L;
            if (nextFrameEnd % RTCORE_UPDATE_LOG_INTERVAL != 0L) {
                return false;
            }
            String backendSummary = rtCore.summary().backendSummary();
            return backendSummary.contains("pendingSections=")
                    && !backendSummary.contains("pendingSections=0");
        }

        RendererFrameCommitPlan commitPlan = update.commitPlan();
        boolean touchesMeshBackend = commitPlan.hasSectionAccelerationWork();
        boolean touchesDynamicBackend = update.hasDynamicContent();
        if (!touchesMeshBackend && !touchesDynamicBackend) {
            return false;
        }
        long logged = loggedRtCoreFrameUpdates.incrementAndGet();
        return logged <= INITIAL_RTCORE_UPDATE_LOGS || logged % RTCORE_UPDATE_LOG_INTERVAL == 0L;
    }

    private void maybeLogRtFrameSnapshot() {
        RtFrameSnapshot snapshot = rtCore.latestFrameSnapshot();
        if (snapshot == null) {
            return;
        }
        long sequence = snapshot.frameStateSequence();
        long previous = lastLoggedRtFrameSnapshotSequence.get();
        if (sequence == previous || !lastLoggedRtFrameSnapshotSequence.compareAndSet(previous, sequence)) {
            return;
        }
        long logged = loggedRtFrameSnapshots.incrementAndGet();
        if (logged <= INITIAL_RT_FRAME_SNAPSHOT_LOGS || logged % RT_FRAME_SNAPSHOT_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info("rt frame snapshot ready: {}", snapshot.asLogFragment());
        }
    }

    private void maybeLogRtRuntimeActivity(long frameEnds) {
        if (frameEnds > INITIAL_RT_RUNTIME_ACTIVITY_LOGS
                && frameEnds % RT_RUNTIME_ACTIVITY_LOG_INTERVAL != 0L) {
            return;
        }
        RtCore.RuntimeActivity activity = rtCore.runtimeActivity();
        if (!activity.hasFrameDispatch()) {
            return;
        }
        long dispatches = activity.frameDispatches();
        long previousDispatches = lastLoggedRtRuntimeDispatches.get();
        long pendingPolls = activity.pendingFramePolls();
        if (!activity.pendingFrame()) {
            lastLoggedRtRuntimePendingPolls.set(0L);
        }
        long previousPendingPolls = lastLoggedRtRuntimePendingPolls.get();
        boolean dispatchChanged = dispatches != previousDispatches
                && lastLoggedRtRuntimeDispatches.compareAndSet(previousDispatches, dispatches);
        boolean pendingFrameMilestone = activity.pendingFrame()
                && pendingPolls > previousPendingPolls
                && (pendingPolls == 1L || pendingPolls % RT_RUNTIME_ACTIVITY_LOG_INTERVAL == 0L)
                && lastLoggedRtRuntimePendingPolls.compareAndSet(previousPendingPolls, pendingPolls);
        if (!dispatchChanged && !pendingFrameMilestone) {
            return;
        }
        long logged = loggedRtRuntimeActivity.incrementAndGet();
        if (pendingFrameMilestone
                || logged <= INITIAL_RT_RUNTIME_ACTIVITY_LOGS
                || logged % RT_RUNTIME_ACTIVITY_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info("rt runtime dispatch active: {}", activity.asLogFragment());
        }
    }

    private void maybeLogPresentation() {
        if (!RtPresentationBridge.enabled()) {
            return;
        }

        long failures = presentationBridge.failureCount();
        long previousFailures = lastLoggedPresentationFailures.get();
        if (failures > previousFailures && lastLoggedPresentationFailures.compareAndSet(previousFailures, failures)) {
            if (failures <= INITIAL_PRESENTATION_LOGS || failures % PRESENTATION_LOG_INTERVAL == 0L) {
                MCVulkanRT.LOGGER.warn("rt presentation bridge failure: {}", presentationBridge.summary().asLogFragment());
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
        if (logged <= INITIAL_PRESENTATION_LOGS || logged % PRESENTATION_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info("rt presentation frame ready: {}", presentationBridge.summary().asLogFragment());
        }
    }

    private static double currentFrameRate(RendererTelemetry.FrameRateSnapshot frameRate) {
        try {
            return Double.parseDouble(frameRate.currentFps());
        } catch (NumberFormatException ignored) {
            return 0.0D;
        }
    }

    private void maybeLogPipelineStatus(long frameEnds) {
        PipelineStatusLogGate.Decision decision = pipelineStatusLogGate.evaluate(
                frameEnds,
                telemetry.slowFrameCount(),
                presentationBridge.failureCount()
        );
        if (!decision.shouldLog()) {
            return;
        }

        RendererTelemetry.FrameRateSnapshot frameRate = telemetry.frameRateSnapshot();
        RtPresentationBridge.PresentationSummary presentation = presentationBridge.summary();

        String message =
                "rt pipeline status: reason={}, frameEnds={}, {}, skippedInvalidFrameEndAccepts={}, telemetry={}, updateLoop={}, rtCore={}, {}, {}, {}, presentation={}, timing={}, mcFrameTiming={}, mcFramePacing={}, {}, {}";
        OwnershipChainSnapshot ownership = ownershipChainSnapshot();
        Object[] args = {
                decision.reason(),
                frameEnds,
                frameRate.asLogFragment(),
                skippedInvalidFrameEndAccepts.get(),
                telemetry.summary(),
                updateLoop.summary(),
                rtCore.summary().asLogFragment(),
                rtCore.sceneReadiness().asLogFragment(),
                rendererBacklogSnapshot().asLogFragment(),
                rtCore.runtimeActivity().asLogFragment(),
                presentation.asLogFragment(),
                frameEndTiming.snapshot().asLogFragment(),
                MinecraftRenderFrameTiming.summary(),
                MinecraftFramePacingPolicy.summary(),
                RenderObservationHooks.bridgeOwnershipSnapshot().asLogFragment(),
                ownership.asLogFragment()
        };
        if (decision.warn()) {
            MCVulkanRT.LOGGER.warn(message, args);
        } else {
            MCVulkanRT.LOGGER.info(message, args);
        }
    }

    private OwnershipChainSnapshot ownershipChainSnapshot() {
        SceneDatabase.OwnershipSnapshot scene = sceneDatabase.ownershipSnapshot();
        RendererUpdateLoop.OwnershipSnapshot cpu = updateLoop.ownershipSnapshot();
        RtCore.NativeTerrainOwnership nativeOwnership = rtCore.nativeTerrainOwnership();
        Set<ChunkKey> visiblePins = scene.visibleChunkPins();
        Set<ChunkKey> streamingPins = scene.streamingChunkPins();
        Set<SectionKey> foreground = cpu.foregroundSectionKeys();
        return new OwnershipChainSnapshot(
                scene.asLogFragment(),
                classifySectionOwnership(scene.residentSectionKeys(), visiblePins, streamingPins, foreground),
                classifySectionOwnership(cpu.pendingSectionKeys(), visiblePins, streamingPins, foreground),
                classifySectionOwnership(cpu.cachedMeshSectionKeys(), visiblePins, streamingPins, foreground),
                classifySectionOwnership(cpu.knownRenderableSectionKeys(), visiblePins, streamingPins, foreground),
                classifySectionOwnership(nativeOwnership.sourceSectionKeys(), visiblePins, streamingPins, foreground),
                classifySectionOwnership(nativeOwnership.queuedSectionKeys(), visiblePins, streamingPins, foreground),
                classifySectionOwnership(nativeOwnership.recordingSectionKeys(), visiblePins, streamingPins, foreground),
                classifySectionOwnership(nativeOwnership.gpuInFlightSectionKeys(), visiblePins, streamingPins, foreground),
                classifySectionOwnership(nativeOwnership.activeSectionKeys(), visiblePins, streamingPins, foreground),
                classifySectionOwnership(nativeOwnership.boundSectionKeys(), visiblePins, streamingPins, foreground),
                nativeOwnership.authoritativeForegroundSectionKeys().size(),
                cpu.pendingBridgeChunkKeys().size()
        );
    }

    private static SectionOwnershipCounts classifySectionOwnership(
            Set<SectionKey> keys,
            Set<ChunkKey> visiblePins,
            Set<ChunkKey> streamingPins,
            Set<SectionKey> foregroundKeys
    ) {
        int evictable = 0;
        int visibleOnly = 0;
        int streamingOnly = 0;
        int both = 0;
        int foreground = 0;
        for (SectionKey key : keys) {
            boolean visible = visiblePins.contains(key.chunkKey());
            boolean streaming = streamingPins.contains(key.chunkKey());
            if (visible && streaming) {
                both++;
            } else if (visible) {
                visibleOnly++;
            } else if (streaming) {
                streamingOnly++;
            } else {
                evictable++;
            }
            if (foregroundKeys.contains(key)) {
                foreground++;
            }
        }
        return new SectionOwnershipCounts(keys.size(), evictable, visibleOnly, streamingOnly, both, foreground);
    }

    private record SectionOwnershipCounts(
            int total,
            int evictable,
            int visibleOnly,
            int streamingOnly,
            int bothPinned,
            int foreground
    ) {
        private SectionOwnershipCounts {
            if (total < 0 || evictable < 0 || visibleOnly < 0 || streamingOnly < 0
                    || bothPinned < 0 || foreground < 0
                    || evictable + visibleOnly + streamingOnly + bothPinned != total
                    || foreground > total) {
                throw new IllegalArgumentException("section ownership counts must form a complete partition");
            }
        }

        private String asLogFragment() {
            return total + "(evictable:" + evictable
                    + ",visibleOnly:" + visibleOnly
                    + ",streamingOnly:" + streamingOnly
                    + ",both:" + bothPinned
                    + ",foreground:" + foreground + ")";
        }
    }

    private record OwnershipChainSnapshot(
            String sceneSummary,
            SectionOwnershipCounts resident,
            SectionOwnershipCounts pending,
            SectionOwnershipCounts mesh,
            SectionOwnershipCounts renderable,
            SectionOwnershipCounts nativeSource,
            SectionOwnershipCounts nativeQueued,
            SectionOwnershipCounts nativeRecording,
            SectionOwnershipCounts nativeGpu,
            SectionOwnershipCounts nativeActive,
            SectionOwnershipCounts nativeBound,
            int nativeAuthoritativeForeground,
            int pendingBridgeChunks
    ) {
        private String asLogFragment() {
            return sceneSummary
                    + ", ownershipChain{resident=" + resident.asLogFragment()
                    + ", pending=" + pending.asLogFragment()
                    + ", mesh=" + mesh.asLogFragment()
                    + ", renderable=" + renderable.asLogFragment()
                    + ", nativeSource=" + nativeSource.asLogFragment()
                    + ", nativeQueued=" + nativeQueued.asLogFragment()
                    + ", nativeRecording=" + nativeRecording.asLogFragment()
                    + ", nativeGpu=" + nativeGpu.asLogFragment()
                    + ", nativeActive=" + nativeActive.asLogFragment()
                    + ", nativeBound=" + nativeBound.asLogFragment()
                    + ", nativeForeground=" + nativeAuthoritativeForeground
                    + ", pendingBridgeChunks=" + pendingBridgeChunks
                    + "}";
        }
    }

    private void maybeLogRenderReplacementFrame() {
        long frames = renderReplacementFrames.get();
        if (frames <= INITIAL_PRESENTATION_LOGS || frames % PRESENTATION_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info(
                    "rt render replacement frame accepted: attempts={}, frames={}, vanillaFallback={}, failClosed={}, clearedFailClosed={}, held={}, clearFailures={}, skippedDisabled={}, skippedMissingSnapshot={}, skippedSceneNotReady={}, skippedPresentation={}",
                    renderReplacementAttempts.get(),
                    frames,
                    vanillaFallbackRenderReplacementFrames.get(),
                    failClosedRenderReplacementFrames.get(),
                    clearedFailClosedRenderReplacementFrames.get(),
                    heldRenderReplacementFrames.get(),
                    failedFailClosedRenderReplacementClears.get(),
                    skippedRenderReplacementDisabled.get(),
                    skippedRenderReplacementMissingSnapshot.get(),
                    skippedRenderReplacementSceneNotReady.get(),
                    skippedRenderReplacementPresentation.get()
            );
        }
    }

    private void maybeLogRenderReplacementHeld(String reason) {
        long frames = heldRenderReplacementFrames.get();
        if (frames <= INITIAL_PRESENTATION_LOGS || frames % PRESENTATION_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info(
                    "rt render replacement front-buffer held: reason={}, attempts={}, held={}, preTakeoverDeferred={}, acceptedFrames={}, vanillaFallback={}, failClosed={}, clearedFailClosed={}, skippedMissingSnapshot={}, skippedSceneNotReady={}, skippedPresentation={}",
                    reason,
                    renderReplacementAttempts.get(),
                    frames,
                    deferredPreTakeoverRenderReplacementFrames.get(),
                    renderReplacementFrames.get(),
                    vanillaFallbackRenderReplacementFrames.get(),
                    failClosedRenderReplacementFrames.get(),
                    clearedFailClosedRenderReplacementFrames.get(),
                    skippedRenderReplacementMissingSnapshot.get(),
                    skippedRenderReplacementSceneNotReady.get(),
                    skippedRenderReplacementPresentation.get()
            );
        }
    }

    private void maybeLogRenderReplacementPreTakeoverDeferred(String reason) {
        long frames = deferredPreTakeoverRenderReplacementFrames.get();
        if (frames <= INITIAL_PRESENTATION_LOGS || frames % PRESENTATION_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info(
                    "rt render replacement pre-takeover deferred: reason={}, attempts={}, deferred={}, acceptedFrames={}, held={}, failClosed={}, skippedMissingSnapshot={}, skippedSceneNotReady={}, skippedPresentation={}",
                    reason,
                    renderReplacementAttempts.get(),
                    frames,
                    renderReplacementFrames.get(),
                    heldRenderReplacementFrames.get(),
                    failClosedRenderReplacementFrames.get(),
                    skippedRenderReplacementMissingSnapshot.get(),
                    skippedRenderReplacementSceneNotReady.get(),
                    skippedRenderReplacementPresentation.get()
            );
        }
    }

    private void maybeLogRenderReplacementVanillaFallback(String reason) {
        long frames = vanillaFallbackRenderReplacementFrames.get();
        if (frames <= INITIAL_PRESENTATION_LOGS || frames % PRESENTATION_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info(
                    "rt render replacement vanilla fallback: reason={}, attempts={}, vanillaFallback={}, held={}, acceptedFrames={}, skippedMissingSnapshot={}, skippedSceneNotReady={}, skippedPresentation={}",
                    reason,
                    renderReplacementAttempts.get(),
                    frames,
                    heldRenderReplacementFrames.get(),
                    renderReplacementFrames.get(),
                    skippedRenderReplacementMissingSnapshot.get(),
                    skippedRenderReplacementSceneNotReady.get(),
                    skippedRenderReplacementPresentation.get()
            );
        }
    }

    private void maybeLogRenderReplacementFailClosed(String reason) {
        long frames = failClosedRenderReplacementFrames.get();
        if (frames <= INITIAL_PRESENTATION_LOGS || frames % PRESENTATION_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info(
                    "rt render replacement fail-closed: reason={}, attempts={}, failClosed={}, clearedFailClosed={}, held={}, preTakeoverDeferred={}, clearFailures={}, acceptedFrames={}, skippedMissingSnapshot={}, skippedSceneNotReady={}, skippedPresentation={}",
                    reason,
                    renderReplacementAttempts.get(),
                    frames,
                    clearedFailClosedRenderReplacementFrames.get(),
                    heldRenderReplacementFrames.get(),
                    deferredPreTakeoverRenderReplacementFrames.get(),
                    failedFailClosedRenderReplacementClears.get(),
                    renderReplacementFrames.get(),
                    skippedRenderReplacementMissingSnapshot.get(),
                    skippedRenderReplacementSceneNotReady.get(),
                    skippedRenderReplacementPresentation.get()
            );
        }
    }

    private RtScenePresentationGate.Decision presentationGateDecision(RtFrameSnapshot snapshot) {
        return RtScenePresentationGate.evaluate(snapshot, rtCore.sceneReadiness(), rendererBacklogSnapshot());
    }

    private RtVisualOutputGate.Decision visualOutputDecision(
            String path,
            RtFrameSnapshot snapshot,
            VisualStabilityTracker stabilityTracker
    ) {
        SceneReadinessSnapshot readinessSnapshot = sceneReadinessSnapshot();
        RtScenePresentationGate.Decision sceneDecision = RtScenePresentationGate.evaluate(
                snapshot,
                readinessSnapshot.readiness(),
                readinessSnapshot.backlog()
        );
        RtScenePresentationGate.Decision candidateDecision =
                RtScenePresentationGate.evaluateVisualOutputCandidate(
                        snapshot,
                        readinessSnapshot.readiness(),
                        readinessSnapshot.backlog()
                );
        boolean visualOutputExperimentEnabled = RtVisualOutputGate.experimentalVisualOutputEnabled();
        RtVisualOutputGate.Decision visualDecision = RtVisualOutputGate.evaluate(
                path,
                visualOutputExperimentEnabled ? candidateDecision : sceneDecision
        );
        VisualStabilityTracker.Decision stabilityDecision = stabilityTracker.evaluate(
                snapshot,
                candidateDecision,
                readinessSnapshot.readiness(),
                readinessSnapshot.backlog(),
                visualOutputExperimentEnabled
        );
        return visualDecisionWithStability(visualDecision, sceneDecision, stabilityDecision);
    }

    private RtVisualOutputGate.Decision visualOutputDecision(
            String path,
            RtCore.SharedFrameState sharedFrameState,
            VisualStabilityTracker stabilityTracker
    ) {
        Objects.requireNonNull(sharedFrameState, "sharedFrameState");
        if (!sharedFrameState.available()) {
            throw new IllegalArgumentException("shared frame state must be available");
        }
        SceneReadinessSnapshot readinessSnapshot = sceneReadinessSnapshot();
        RtScenePresentationGate.Decision sceneDecision = sharedFrameSceneDecision(
                readinessSnapshot.readiness(),
                readinessSnapshot.backlog()
        );
        RtScenePresentationGate.Decision candidateDecision = foregroundSectionEpoch.evaluatePresentationFrame(
                updateLoop.latestFrameState(),
                sectionMeshCache,
                updateLoop.snapshotPendingTerrainSectionKeys(),
                updateLoop.snapshotPendingTerrainSectionRevisions(),
                updateLoop.snapshotPendingTerrainSectionSourceFlags(),
                sharedFrameState,
                readinessSnapshot.readiness()
        );
        boolean visualOutputExperimentEnabled = RtVisualOutputGate.experimentalVisualOutputEnabled();
        boolean foregroundReplacementGate = "renderReplacement".equals(path);
        RtVisualOutputGate.Decision visualDecision = RtVisualOutputGate.evaluate(
                path,
                visualOutputExperimentEnabled || foregroundReplacementGate ? candidateDecision : sceneDecision
        );
        VisualStabilityTracker.Decision stabilityDecision = stabilityTracker.evaluate(
                sharedFrameState.frameStateSequence(),
                candidateDecision,
                readinessSnapshot.readiness(),
                readinessSnapshot.backlog(),
                visualOutputExperimentEnabled || foregroundReplacementGate
        );
        return visualDecisionWithStability(visualDecision, sceneDecision, stabilityDecision);
    }

    static RtVisualOutputGate.Decision visualDecisionWithStability(
            RtVisualOutputGate.Decision visualDecision,
            RtScenePresentationGate.Decision strictSceneDecision,
            VisualStabilityTracker.Decision stabilityDecision
    ) {
        Objects.requireNonNull(visualDecision, "visualDecision");
        Objects.requireNonNull(strictSceneDecision, "strictSceneDecision");
        Objects.requireNonNull(stabilityDecision, "stabilityDecision");
        if (!visualDecision.accepted()) {
            return visualDecision.withStabilityDecision(stabilityDecision);
        }
        if (!stabilityDecision.accepted()) {
            return RtVisualOutputGate.Decision.rejected(stabilityDecision.reason(), strictSceneDecision)
                    .withStabilityDecision(stabilityDecision);
        }
        return visualDecision.withStabilityDecision(stabilityDecision);
    }

    private static RtScenePresentationGate.Decision sharedFrameSceneDecision(
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog
    ) {
        return sharedFrameDecision(sceneReadiness, rendererBacklog);
    }

    private static RtScenePresentationGate.Decision sharedFrameDecision(
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog
    ) {
        Objects.requireNonNull(sceneReadiness, "sceneReadiness");
        Objects.requireNonNull(rendererBacklog, "rendererBacklog");
        String strictReason = sceneReadiness.frameDispatchBlockReason(rendererBacklog);
        if (RtSceneReadiness.READY_REASON.equals(strictReason)) {
            return RtScenePresentationGate.Decision.accepted(strictReason, 1.0F);
        }
        float sectionCoverage = sharedSectionCoverage(sceneReadiness, rendererBacklog);
        return RtScenePresentationGate.Decision.rejected(strictReason, sectionCoverage);
    }

    static float sharedSectionCoverage(
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog
    ) {
        Objects.requireNonNull(sceneReadiness, "sceneReadiness");
        Objects.requireNonNull(rendererBacklog, "rendererBacklog");
        int referenceSections = rendererBacklog.rtCoverageReferenceSections();
        if (referenceSections <= 0) {
            return sceneReadiness.hasWorldInstances() ? 1.0F : 0.0F;
        }
        return Math.min(1.0F, sceneReadiness.builtSectionInstances() / (float) referenceSections);
    }

    private SceneReadinessSnapshot sceneReadinessSnapshot() {
        return new SceneReadinessSnapshot(rtCore.sceneReadiness(), rendererBacklogSnapshot());
    }

    private void maybeLogPresentationGateSkip(String path, RtVisualOutputGate.Decision decision) {
        long skipped = loggedSceneGateSkips.incrementAndGet();
        if (skipped <= INITIAL_PRESENTATION_LOGS || skipped % PRESENTATION_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info(
                    "rt presentation gated path={}, {}, {}, rendererBacklog={}, skippedPostVanillaPresentation={}, skippedPresentationSceneNotReady={}, skippedRenderReplacementSceneNotReady={}",
                    path,
                    decision.asLogFragment(),
                    rtCore.sceneReadiness().asLogFragment(),
                    rendererBacklogSnapshot().asLogFragment(),
                    skippedPostVanillaPresentation.get(),
                    skippedPresentationSceneNotReady.get(),
                    skippedRenderReplacementSceneNotReady.get()
            );
        }
    }

    static RtVisualOutputGate.Decision postVanillaPresentationDecision(RtVisualOutputGate.Decision visualDecision) {
        Objects.requireNonNull(visualDecision, "visualDecision");
        return RtVisualOutputGate.Decision
                .rejected("postVanillaPresentationDisabled", visualDecision.sceneDecision())
                .withStabilityDecision(visualDecision.stabilityDecision());
    }

    static boolean renderReplacementDecisionAllowsPresentation(RtVisualOutputGate.Decision visualDecision) {
        Objects.requireNonNull(visualDecision, "visualDecision");
        String sceneReason = visualDecision.sceneDecision().reason();
        return visualDecision.accepted()
                && visualDecision.sceneDecision().accepted()
                && (RtSceneReadiness.READY_REASON.equals(sceneReason)
                || RtForegroundSectionEpoch.READY_REASON.equals(sceneReason));
    }

    static boolean renderReplacementAllowsFreshSharedRefresh(
            RtVisualOutputGate.Decision visualDecision,
            long sharedFrameSequence,
            long expectedFrameStateSequence,
            boolean committedReplacementFrame
    ) {
        return renderReplacementAllowsFreshSharedRefresh(
                visualDecision,
                sharedFrameSequence,
                expectedFrameStateSequence,
                committedReplacementFrame,
                false
        );
    }

    static boolean renderReplacementAllowsFreshSharedRefresh(
            RtVisualOutputGate.Decision visualDecision,
            long sharedFrameSequence,
            long expectedFrameStateSequence,
            boolean committedReplacementFrame,
            boolean completedForegroundCompatible
    ) {
        Objects.requireNonNull(visualDecision, "visualDecision");
        if (renderReplacementDecisionAllowsPresentation(visualDecision)
                || sharedFrameSequence < 0L
                || !RtPresentationBridge.sharedFrameFreshEnough(sharedFrameSequence, expectedFrameStateSequence)) {
            return false;
        }
        /*
         * A completed shared frame is the current immutable RT generation. Its
         * frozen-epoch check independently proves geometry, content revisions,
         * TLAS coverage, and frame freshness, so successor streaming must not
         * prevent that generation from performing the initial takeover. This
         * mirrors UE's current/successor resource ownership: pending work may
         * delay promotion of the successor, never usefully invalidate the
         * complete generation that is already safe to dispatch and present.
         */
        if (completedForegroundCompatible && completedForegroundRefreshAllowed(visualDecision)) {
            return true;
        }
        return committedReplacementFrame && visualDecisionIsStrictReadyFreshnessWait(visualDecision);
    }

    private static boolean completedForegroundRefreshAllowed(RtVisualOutputGate.Decision visualDecision) {
        String sceneReason = visualDecision.sceneDecision().reason();
        String decisionReason = visualDecision.reason();
        return !RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON.equals(decisionReason)
                && !RtSceneReadiness.WORLD_TLAS_HAS_NO_WORLD_GEOMETRY_REASON.equals(decisionReason)
                && !RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON.equals(sceneReason)
                && !RtSceneReadiness.WORLD_TLAS_HAS_NO_WORLD_GEOMETRY_REASON.equals(sceneReason);
    }

    private static boolean visualDecisionIsStrictReadyFreshnessWait(RtVisualOutputGate.Decision visualDecision) {
        /*
         * A fresh shared RT image may replace a stale held image only while the
         * complete scene is waiting for stability/freshness bookkeeping. Do not
         * refresh the visible window for transient scene failures: a stale or
         * partial world TLAS is exactly how terrain holes, floating tree crowns,
         * and giant black silhouettes leak into the user's main view.
         */
        if (!visualDecision.sceneDecision().accepted()
                || !RtSceneReadiness.READY_REASON.equals(visualDecision.sceneDecision().reason())) {
            return false;
        }
        String reason = visualDecision.reason();
        return VisualStabilityTracker.WAITING_FOR_STABLE_READY_FRAMES_REASON.equals(reason)
                || VisualStabilityTracker.WAITING_FOR_FRESH_FRAME_REASON.equals(reason);
    }

    public record FrameEndTimingSnapshot(
            RtPresentationBridge.TimingSnapshot total,
            RtPresentationBridge.TimingSnapshot telemetry,
            RtPresentationBridge.TimingSnapshot drain,
            RtPresentationBridge.TimingSnapshot acceptCore,
            RtPresentationBridge.TimingSnapshot remember,
            RtPresentationBridge.TimingSnapshot logGate,
            RtPresentationBridge.TimingSnapshot backfill,
            RtPresentationBridge.TimingSnapshot diagnostics
    ) {
        public FrameEndTimingSnapshot {
            total = Objects.requireNonNull(total, "total");
            telemetry = Objects.requireNonNull(telemetry, "telemetry");
            drain = Objects.requireNonNull(drain, "drain");
            acceptCore = Objects.requireNonNull(acceptCore, "acceptCore");
            remember = Objects.requireNonNull(remember, "remember");
            logGate = Objects.requireNonNull(logGate, "logGate");
            backfill = Objects.requireNonNull(backfill, "backfill");
            diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        }

        public String overlayFragment() {
            return "frameEnd " + total.lastMicros() + " us"
                    + " | drain " + drain.lastMicros() + " us"
                    + " | rtAccept " + acceptCore.lastMicros() + " us"
                    + " | remember " + remember.lastMicros() + " us"
                    + " | logGate " + logGate.lastMicros() + " us"
                    + " | backfill " + backfill.lastMicros() + " us"
                    + " | diag " + diagnostics.lastMicros() + " us";
        }

        String asLogFragment() {
            return "frameEndTiming{"
                    + total.asLogFragment()
                    + ", " + telemetry.asLogFragment()
                    + ", " + drain.asLogFragment()
                    + ", " + acceptCore.asLogFragment()
                    + ", " + remember.asLogFragment()
                    + ", " + logGate.asLogFragment()
                    + ", " + backfill.asLogFragment()
                    + ", " + diagnostics.asLogFragment()
                    + "}";
        }
    }

    private static final class FrameEndTiming {
        private final StageTiming total = new StageTiming("total");
        private final StageTiming telemetry = new StageTiming("telemetry");
        private final StageTiming drain = new StageTiming("drain");
        private final StageTiming acceptCore = new StageTiming("rtAccept");
        private final StageTiming remember = new StageTiming("remember");
        private final StageTiming logGate = new StageTiming("logGate");
        private final StageTiming backfill = new StageTiming("backfill");
        private final StageTiming diagnostics = new StageTiming("diagnostics");

        private FrameEndTimingSnapshot snapshot() {
            return new FrameEndTimingSnapshot(
                    total.snapshot(),
                    telemetry.snapshot(),
                    drain.snapshot(),
                    acceptCore.snapshot(),
                    remember.snapshot(),
                    logGate.snapshot(),
                    backfill.snapshot(),
                    diagnostics.snapshot()
            );
        }
    }

    private static final class StageTiming {
        private final String name;
        private long samples;
        private long lastMicros;
        private long maxMicros;
        private long totalMicros;

        private StageTiming(String name) {
            this.name = Objects.requireNonNull(name, "name");
        }

        private void record(long elapsedNanos) {
            long micros = nanosToMicros(elapsedNanos);
            samples++;
            lastMicros = micros;
            maxMicros = Math.max(maxMicros, micros);
            totalMicros += micros;
        }

        private RtPresentationBridge.TimingSnapshot snapshot() {
            return new RtPresentationBridge.TimingSnapshot(
                    name,
                    samples,
                    lastMicros,
                    maxMicros,
                    samples == 0L ? 0L : totalMicros / samples
            );
        }
    }

    private static long nanosToMicros(long nanos) {
        if (nanos <= 0L) {
            return 0L;
        }
        return Math.max(1L, (nanos + 999L) / 1_000L);
    }

    private static long positiveLongProperty(String name, long defaultValue) {
        if (defaultValue <= 0L) {
            throw new IllegalArgumentException("defaultValue must be positive");
        }
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed > 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static long defaultPipelineStatusSlowFrameLogInterval() {
        return MinecraftFramePacingPolicy.smokeHighFpsBenchmarkEnabled()
                ? DEFAULT_SMOKE_PIPELINE_STATUS_SLOW_FRAME_LOG_INTERVAL
                : DEFAULT_PIPELINE_STATUS_SLOW_FRAME_LOG_INTERVAL;
    }

    private static long nonNegativeLongProperty(String name, long defaultValue) {
        if (defaultValue < 0L) {
            throw new IllegalArgumentException("defaultValue must be non-negative");
        }
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed >= 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    static final class FrameEndTimingLogGate {
        private final long frameInterval;
        private final long slowFrameInterval;
        private long slowFrameSamples;
        private long lastLoggedFrameEnds;
        private long lastLoggedSlowFrameSamples;

        FrameEndTimingLogGate(long frameInterval, long slowFrameInterval) {
            if (frameInterval <= 0L) {
                throw new IllegalArgumentException("frameInterval must be positive");
            }
            if (slowFrameInterval <= 0L) {
                throw new IllegalArgumentException("slowFrameInterval must be positive");
            }
            this.frameInterval = frameInterval;
            this.slowFrameInterval = slowFrameInterval;
        }

        synchronized Decision evaluate(long frameEnds, boolean slowFrame) {
            if (frameEnds <= 0L) {
                throw new IllegalArgumentException("frameEnds must be positive");
            }

            if (slowFrame) {
                slowFrameSamples++;
            }
            boolean initial = frameEnds <= INITIAL_PIPELINE_STATUS_LOGS;
            boolean periodic = frameEnds % frameInterval == 0L;
            boolean slowFrameMilestone = slowFrame
                    && slowFrameSamples > lastLoggedSlowFrameSamples
                    && shouldLogCount(slowFrameSamples, slowFrameInterval);
            if (frameEnds == lastLoggedFrameEnds && !slowFrameMilestone) {
                return Decision.skip(slowFrameSamples);
            }
            if (!initial && !periodic && !slowFrameMilestone) {
                return Decision.skip(slowFrameSamples);
            }

            lastLoggedFrameEnds = frameEnds;
            if (slowFrameMilestone) {
                lastLoggedSlowFrameSamples = slowFrameSamples;
            }
            return Decision.log(reason(initial, periodic, slowFrameMilestone), slowFrameSamples);
        }

        private static boolean shouldLogCount(long count, long interval) {
            return count == 1L || (count > 0L && count % interval == 0L);
        }

        private static String reason(boolean initial, boolean periodic, boolean slowFrameMilestone) {
            StringBuilder reason = new StringBuilder();
            appendReason(reason, initial, "initial");
            appendReason(reason, periodic, "periodic");
            appendReason(reason, slowFrameMilestone, "slowFrame");
            return reason.toString();
        }

        private static void appendReason(StringBuilder reason, boolean active, String value) {
            if (!active) {
                return;
            }
            if (!reason.isEmpty()) {
                reason.append('+');
            }
            reason.append(value);
        }

        record Decision(boolean shouldLog, String reason, long slowFrameSamples) {
            Decision {
                reason = reason == null ? "" : reason;
            }

            static Decision skip(long slowFrameSamples) {
                return new Decision(false, "skip", slowFrameSamples);
            }

            static Decision log(String reason, long slowFrameSamples) {
                return new Decision(true, reason, slowFrameSamples);
            }
        }
    }

    static final class PipelineStatusLogGate {
        private final long frameInterval;
        private final long slowFrameInterval;
        private long lastLoggedFrameEnds;
        private long lastLoggedSlowFrames;
        private long lastLoggedPresentationFailures;

        PipelineStatusLogGate(long frameInterval, long slowFrameInterval) {
            if (frameInterval <= 0L) {
                throw new IllegalArgumentException("frameInterval must be positive");
            }
            if (slowFrameInterval <= 0L) {
                throw new IllegalArgumentException("slowFrameInterval must be positive");
            }
            this.frameInterval = frameInterval;
            this.slowFrameInterval = slowFrameInterval;
        }

        synchronized Decision evaluate(long frameEnds, long slowFrames, long presentationFailures) {
            if (frameEnds <= 0L) {
                throw new IllegalArgumentException("frameEnds must be positive");
            }
            if (slowFrames < 0L) {
                throw new IllegalArgumentException("slowFrames must not be negative");
            }
            if (presentationFailures < 0L) {
                throw new IllegalArgumentException("presentationFailures must not be negative");
            }

            boolean newSlowFrameMilestone = slowFrames > lastLoggedSlowFrames
                    && shouldLogCount(slowFrames, slowFrameInterval);
            boolean newPresentationFailure = presentationFailures > lastLoggedPresentationFailures;
            if (frameEnds == lastLoggedFrameEnds && !newSlowFrameMilestone && !newPresentationFailure) {
                return Decision.skip();
            }

            boolean initial = frameEnds <= INITIAL_PIPELINE_STATUS_LOGS;
            boolean periodic = frameEnds % frameInterval == 0L;
            if (!initial && !periodic && !newSlowFrameMilestone && !newPresentationFailure) {
                return Decision.skip();
            }

            lastLoggedFrameEnds = frameEnds;
            if (newSlowFrameMilestone) {
                lastLoggedSlowFrames = slowFrames;
            }
            if (newPresentationFailure) {
                lastLoggedPresentationFailures = presentationFailures;
            }
            return Decision.log(
                    reason(initial, periodic, newSlowFrameMilestone, newPresentationFailure),
                    newPresentationFailure
            );
        }

        private static boolean shouldLogCount(long count, long interval) {
            return count > 0L && (count <= INITIAL_PIPELINE_STATUS_LOGS || count % interval == 0L);
        }

        private static String reason(
                boolean initial,
                boolean periodic,
                boolean slowFrame,
                boolean presentationFailure
        ) {
            StringBuilder reason = new StringBuilder();
            appendReason(reason, initial, "initial");
            appendReason(reason, periodic, "periodic");
            appendReason(reason, slowFrame, "slowFrame");
            appendReason(reason, presentationFailure, "presentationFailure");
            return reason.toString();
        }

        private static void appendReason(StringBuilder reason, boolean active, String value) {
            if (!active) {
                return;
            }
            if (!reason.isEmpty()) {
                reason.append('+');
            }
            reason.append(value);
        }

        record Decision(boolean shouldLog, boolean warn, String reason) {
            private static final Decision SKIP = new Decision(false, false, "");

            Decision {
                reason = reason == null ? "" : reason;
            }

            static Decision skip() {
                return SKIP;
            }

            static Decision log(String reason, boolean warn) {
                return new Decision(true, warn, reason);
            }
        }
    }

    public static boolean renderReplacementEnabled() {
        String configured = System.getProperty(RENDER_REPLACEMENT_ENABLED_PROPERTY);
        if (configured == null || configured.isBlank()) {
            return DEFAULT_RENDER_REPLACEMENT_ENABLED;
        }
        return !"false".equalsIgnoreCase(configured);
    }

    static boolean renderReplacementFailClosedEnabled() {
        /*
         * Render replacement is now fail-closed by policy. The legacy system
         * property remains readable for old launch scripts, but it must not
         * re-enable the vanilla/OpenGL fallback path after RT has claimed the
         * main world render target.
         */
        return true;
    }

    private static int visualOutputMinStableFramesByProperty() {
        String value = System.getProperty(VISUAL_OUTPUT_MIN_STABLE_FRAMES_PROPERTY);
        if (value == null || value.isBlank()) {
            return DEFAULT_VISUAL_OUTPUT_MIN_STABLE_FRAMES;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : DEFAULT_VISUAL_OUTPUT_MIN_STABLE_FRAMES;
        } catch (NumberFormatException ignored) {
            return DEFAULT_VISUAL_OUTPUT_MIN_STABLE_FRAMES;
        }
    }

    private static int visualOutputMaxTransientUnreadyFramesByProperty() {
        String value = System.getProperty(VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES_PROPERTY);
        if (value == null || value.isBlank()) {
            return DEFAULT_VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed >= 0 ? parsed : DEFAULT_VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES;
        } catch (NumberFormatException ignored) {
            return DEFAULT_VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES;
        }
    }

    static final class VisualStabilityTracker {
        static final String WAITING_FOR_STABLE_READY_FRAMES_REASON =
                "visualOutputWaitingForStableReadyFrames";
        static final String WAITING_FOR_FRESH_FRAME_REASON =
                "visualOutputWaitingForFreshStableFrame";
        private static final String TRANSIENT_UNREADY_EXHAUSTED_REASON =
                "visualOutputTransientUnreadyExhausted";
        static final String TRANSIENT_UNREADY_GRACE_REASON =
                "visualOutputTransientUnreadyGrace";
        private static final String SEQUENCE_REGRESSED_REASON =
                "visualOutputFrameSequenceRegressed";

        private final int requiredStableFrames;
        private final int maxTransientUnreadyFrames;
        private long lastAcceptedSequence = -1L;
        private long lastAcceptedBuiltRevision = -1L;
        private int stableFrames;
        private int transientUnreadyFrames;

        VisualStabilityTracker(int requiredStableFrames) {
            this(requiredStableFrames, DEFAULT_VISUAL_OUTPUT_MAX_TRANSIENT_UNREADY_FRAMES);
        }

        VisualStabilityTracker(int requiredStableFrames, int maxTransientUnreadyFrames) {
            if (requiredStableFrames <= 0) {
                throw new IllegalArgumentException("requiredStableFrames must be positive");
            }
            if (maxTransientUnreadyFrames < 0) {
                throw new IllegalArgumentException("maxTransientUnreadyFrames must not be negative");
            }
            this.requiredStableFrames = requiredStableFrames;
            this.maxTransientUnreadyFrames = maxTransientUnreadyFrames;
        }

        synchronized Decision evaluate(
                RtFrameSnapshot snapshot,
                RtScenePresentationGate.Decision sceneDecision,
                RtSceneReadiness sceneReadiness,
                RendererUpdateLoop.BacklogSnapshot rendererBacklog,
                boolean visualOutputCandidate
        ) {
            Objects.requireNonNull(snapshot, "snapshot");
            return evaluate(
                    snapshot.frameStateSequence(),
                    sceneDecision,
                    sceneReadiness,
                    rendererBacklog,
                    visualOutputCandidate
            );
        }

        synchronized Decision evaluate(
                long frameStateSequence,
                RtScenePresentationGate.Decision sceneDecision,
                RtSceneReadiness sceneReadiness,
                RendererUpdateLoop.BacklogSnapshot rendererBacklog,
                boolean visualOutputCandidate
        ) {
            if (frameStateSequence < 0L) {
                throw new IllegalArgumentException("frameStateSequence must not be negative");
            }
            Objects.requireNonNull(sceneDecision, "sceneDecision");
            Objects.requireNonNull(sceneReadiness, "sceneReadiness");
            Objects.requireNonNull(rendererBacklog, "rendererBacklog");
            if (!visualOutputCandidate) {
                resetHard();
                return Decision.rejected(sceneDecision.reason(), stableFrames, requiredStableFrames);
            }
            if (sceneDecision.accepted()
                    && RtForegroundSectionEpoch.READY_REASON.equals(sceneDecision.reason())) {
                return acceptVerifiedForegroundEpoch(frameStateSequence, sceneReadiness);
            }
            if (!sceneDecision.accepted()) {
                return handleUnreadyScene(frameStateSequence, sceneDecision, sceneReadiness, rendererBacklog);
            }
            if (!RtSceneReadiness.READY_REASON.equals(sceneDecision.reason())) {
                return handleAcceptedNonStrictScene(frameStateSequence, sceneDecision.reason(), sceneReadiness);
            }

            transientUnreadyFrames = 0;
            long sequence = frameStateSequence;
            if (sequence < lastAcceptedSequence) {
                resetHard();
                return Decision.rejected(SEQUENCE_REGRESSED_REASON, stableFrames, requiredStableFrames);
            }
            if (sequence == lastAcceptedSequence) {
                return stableFrames >= requiredStableFrames
                        ? Decision.accepted(stableFrames, requiredStableFrames)
                        : Decision.rejected(WAITING_FOR_FRESH_FRAME_REASON, stableFrames, requiredStableFrames);
            }
            if (lastAcceptedBuiltRevision >= 0L && sceneReadiness.builtRevision() < lastAcceptedBuiltRevision) {
                resetHard();
            }

            lastAcceptedSequence = sequence;
            lastAcceptedBuiltRevision = sceneReadiness.builtRevision();
            stableFrames++;
            return stableFrames >= requiredStableFrames
                    ? Decision.accepted(stableFrames, requiredStableFrames)
                    : Decision.rejected(WAITING_FOR_STABLE_READY_FRAMES_REASON, stableFrames, requiredStableFrames);
        }

        private Decision acceptVerifiedForegroundEpoch(
                long frameStateSequence,
                RtSceneReadiness sceneReadiness
        ) {
            if (frameStateSequence < lastAcceptedSequence) {
                resetHard();
                return Decision.rejected(SEQUENCE_REGRESSED_REASON, stableFrames, requiredStableFrames);
            }
            lastAcceptedSequence = frameStateSequence;
            lastAcceptedBuiltRevision = sceneReadiness.builtRevision();
            stableFrames = requiredStableFrames;
            transientUnreadyFrames = 0;
            return Decision.accepted(RtForegroundSectionEpoch.READY_REASON, stableFrames, requiredStableFrames);
        }

        private Decision handleAcceptedNonStrictScene(
                long frameStateSequence,
                String reason,
                RtSceneReadiness sceneReadiness
        ) {
            if (frameStateSequence < lastAcceptedSequence) {
                resetHard();
                return Decision.rejected(SEQUENCE_REGRESSED_REASON, stableFrames, requiredStableFrames);
            }
            if (lastAcceptedBuiltRevision >= 0L
                    && sceneReadiness.builtRevision() >= 0L
                    && sceneReadiness.builtRevision() < lastAcceptedBuiltRevision) {
                resetHard();
                return Decision.rejected(reason, stableFrames, requiredStableFrames);
            }
            if (frameStateSequence == lastAcceptedSequence) {
                return stableFrames >= requiredStableFrames
                        ? Decision.rejected(TRANSIENT_UNREADY_GRACE_REASON + ":" + reason,
                                stableFrames,
                                requiredStableFrames)
                        : Decision.rejected(WAITING_FOR_FRESH_FRAME_REASON, stableFrames, requiredStableFrames);
            }
            lastAcceptedSequence = frameStateSequence;
            lastAcceptedBuiltRevision = sceneReadiness.builtRevision();
            stableFrames++;
            transientUnreadyFrames = 0;
            return stableFrames >= requiredStableFrames
                    ? Decision.accepted(reason, stableFrames, requiredStableFrames)
                    : Decision.rejected(
                            WAITING_FOR_STABLE_READY_FRAMES_REASON + ":" + reason,
                            stableFrames,
                            requiredStableFrames
                    );
        }

        private Decision handleUnreadyScene(
                long frameStateSequence,
                RtScenePresentationGate.Decision sceneDecision,
                RtSceneReadiness sceneReadiness,
                RendererUpdateLoop.BacklogSnapshot rendererBacklog
        ) {
            if (frameStateSequence < lastAcceptedSequence) {
                resetHard();
                return Decision.rejected(SEQUENCE_REGRESSED_REASON, stableFrames, requiredStableFrames);
            }
            if (lastAcceptedBuiltRevision >= 0L
                    && sceneReadiness.builtRevision() >= 0L
                    && sceneReadiness.builtRevision() < lastAcceptedBuiltRevision) {
                resetHard();
                return Decision.rejected(sceneDecision.reason(), stableFrames, requiredStableFrames);
            }
            if (isTransientUnready(sceneDecision, sceneReadiness, rendererBacklog)) {
                return handleTransientUnready(sceneDecision.reason());
            }
            resetHard();
            return Decision.rejected(sceneDecision.reason(), stableFrames, requiredStableFrames);
        }

        private Decision handleTransientUnready(String reason) {
            if (stableFrames >= requiredStableFrames) {
                if (transientUnreadyFrames >= maxTransientUnreadyFrames) {
                    resetHard();
                    return Decision.rejected(TRANSIENT_UNREADY_EXHAUSTED_REASON, stableFrames, requiredStableFrames);
                }
                transientUnreadyFrames++;
                return Decision.rejected(
                        TRANSIENT_UNREADY_GRACE_REASON + ":" + reason,
                        stableFrames,
                        requiredStableFrames
                );
            }
            if (stableFrames <= 0 || transientUnreadyFrames >= maxTransientUnreadyFrames) {
                resetHard();
                return Decision.rejected(TRANSIENT_UNREADY_EXHAUSTED_REASON, stableFrames, requiredStableFrames);
            }
            transientUnreadyFrames++;
            return Decision.rejected(
                    TRANSIENT_UNREADY_GRACE_REASON + ":" + reason,
                    stableFrames,
                    requiredStableFrames
            );
        }

        private static boolean isTransientUnready(
                RtScenePresentationGate.Decision sceneDecision,
                RtSceneReadiness sceneReadiness,
                RendererUpdateLoop.BacklogSnapshot rendererBacklog
        ) {
            return sceneReadiness.worldTlasReady()
                    && sceneReadiness.hasWorldInstances()
                    && !rendererBacklog.hasUnaccountedRtCoverageGap(
                            sceneReadiness.builtSectionInstances(),
                            sceneReadiness.pendingRtSectionBuilds()
                    )
                    && !RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON.equals(sceneDecision.reason())
                    && !RtSceneReadiness.WORLD_TLAS_HAS_NO_WORLD_GEOMETRY_REASON.equals(sceneDecision.reason())
                    && !"rtFrameTooSparse".equals(sceneDecision.reason());
        }

        private void resetHard() {
            lastAcceptedSequence = -1L;
            lastAcceptedBuiltRevision = -1L;
            stableFrames = 0;
            transientUnreadyFrames = 0;
        }

        record Decision(boolean accepted, String reason, int stableFrames, int requiredStableFrames) {
            Decision {
                reason = Objects.requireNonNull(reason, "reason");
                if (stableFrames < 0) {
                    throw new IllegalArgumentException("stableFrames must not be negative");
                }
                if (requiredStableFrames <= 0) {
                    throw new IllegalArgumentException("requiredStableFrames must be positive");
                }
            }

            static Decision accepted(int stableFrames, int requiredStableFrames) {
                return new Decision(true, RtSceneReadiness.READY_REASON, stableFrames, requiredStableFrames);
            }

            static Decision accepted(String reason, int stableFrames, int requiredStableFrames) {
                return new Decision(true, reason, stableFrames, requiredStableFrames);
            }

            static Decision rejected(String reason, int stableFrames, int requiredStableFrames) {
                return new Decision(false, reason, stableFrames, requiredStableFrames);
            }

            String asLogFragment() {
                return "visualStability{accepted=" + accepted
                        + ", reason=" + reason
                        + ", stableFrames=" + stableFrames
                        + ", requiredStableFrames=" + requiredStableFrames
                        + "}";
            }
        }
    }

    // Kept as a local value object so render replacement and presentation make
    // their gate decision from the same scene/backlog instant.
    private record SceneReadinessSnapshot(
            RtSceneReadiness readiness,
            RendererUpdateLoop.BacklogSnapshot backlog
    ) {
        private SceneReadinessSnapshot {
            readiness = Objects.requireNonNull(readiness, "readiness");
            backlog = Objects.requireNonNull(backlog, "backlog");
        }
    }

    @Override
    public void close() {
        state.set(RendererState.CLOSED);
        try {
            updateLoop.close();
        } finally {
            try {
                presentationBridge.close();
            } finally {
                try {
                    rtCore.close();
                } finally {
                    sceneDatabase.clear();
                    bridge = null;
                }
            }
        }
    }
}
