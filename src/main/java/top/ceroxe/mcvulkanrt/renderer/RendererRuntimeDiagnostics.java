package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.pipeline.RenderTarget;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.MinecraftGpuInteropProbe;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtSceneCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry.RtFrameEndTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererFrameTransactionExecutor;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;
import top.ceroxe.mcvulkanrt.renderer.rt.acceleration.NativeTerrainOwnership;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Read-mostly owner for renderer diagnostics and bounded runtime probes.
 *
 * <p>This component may observe immutable owner snapshots and publish logs/JFR
 * evidence, but it cannot submit scene work or decide presentation. The sole
 * exception is explicit capability/probe activation delegated to the owners
 * that already enforce the render-thread boundary.</p>
 */
final class RendererRuntimeDiagnostics implements RendererDiagnosticsPort {
    private static final long INITIAL_UPDATE_LOGS = 8L;
    private static final long UPDATE_LOG_INTERVAL = 256L;
    private static final long INITIAL_FRAME_SNAPSHOT_LOGS = 4L;
    private static final long FRAME_SNAPSHOT_LOG_INTERVAL = 128L;
    private static final long INITIAL_RUNTIME_ACTIVITY_LOGS = 4L;
    private static final long RUNTIME_ACTIVITY_LOG_INTERVAL = 128L;
    private static final long FRAME_END_SLOW_NANOS = 5_000_000L;
    private static final long GPU_INTEROP_FALLBACK_FRAME_ENDS = 180L;
    private static final long SMOKE_FRAME_END_LOG_INTERVAL = 4_096L;
    private static final long SMOKE_PIPELINE_LOG_INTERVAL = 4_096L;
    private static final long DEFAULT_PIPELINE_LOG_INTERVAL = 120L;
    private static final long DEFAULT_PIPELINE_SLOW_LOG_INTERVAL = 16L;
    private static final long SMOKE_PIPELINE_SLOW_LOG_INTERVAL = 1_000L;
    private static final long DEFAULT_FRAME_END_LOG_INTERVAL = 128L;
    private static final String PIPELINE_LOG_INTERVAL_PROPERTY =
            "mcvulkanrt.telemetry.pipelineStatusFrameInterval";
    private static final String PIPELINE_SLOW_LOG_INTERVAL_PROPERTY =
            "mcvulkanrt.telemetry.pipelineStatusSlowFrameInterval";

    private final AtomicReference<RendererState> rendererState;
    private final SceneDatabase sceneDatabase;
    private final RendererTelemetry telemetry;
    private final SectionGeometryCache geometryCache;
    private final SectionMeshCache sectionMeshCache;
    private final RendererUpdateLoop updateLoop;
    private final RtCore rtCore;
    private final RtPresentationBridge presentationBridge;
    private final RendererPresentationController presentation;
    private final RendererForegroundCoordinator foreground;
    private final RtTakeoverTelemetry takeoverTelemetry;
    private final RtFrameEndTelemetry frameEndTelemetry;
    private final RendererFrameTransactionExecutor frameTransactions;
    private final RendererCapabilityLifecycle capabilityLifecycle;
    private final RendererDiagnosticsPublisher publisher = new RendererDiagnosticsPublisher();

    private final AtomicLong observedFrameEnds = new AtomicLong();
    private final AtomicLong skippedInvalidFrameEndAccepts = new AtomicLong();
    private final AtomicLong loggedRtCoreFrameUpdates = new AtomicLong();
    private final AtomicLong loggedRtFrameSnapshots = new AtomicLong();
    private final AtomicLong lastLoggedRtFrameSnapshotSequence = new AtomicLong(-1L);
    private final AtomicLong loggedRtRuntimeActivity = new AtomicLong();
    private final AtomicLong nextSuccessorEvidenceLogNanos = new AtomicLong();
    private final AtomicLong lastLoggedRtRuntimeDispatches = new AtomicLong();
    private final AtomicLong lastLoggedRtRuntimePendingPolls = new AtomicLong();
    private final AtomicBoolean minecraftGpuInteropProbeLogged = new AtomicBoolean();
    private final AtomicBoolean minecraftGpuInteropFallbackProbeLogged = new AtomicBoolean();
    private final AtomicBoolean openGlExternalMemoryInteropCandidate = new AtomicBoolean();
    private final AtomicBoolean openGlExternalMemoryInteropProbeStarted = new AtomicBoolean();
    private final AtomicBoolean openGlExternalMemoryInteropProbeLogged = new AtomicBoolean();
    private final AtomicBoolean openGlExternalSemaphoreInteropProbeStarted = new AtomicBoolean();
    private final AtomicBoolean openGlExternalSemaphoreInteropProbeLogged = new AtomicBoolean();

    RendererRuntimeDiagnostics(
            AtomicReference<RendererState> rendererState,
            SceneDatabase sceneDatabase,
            RendererTelemetry telemetry,
            SectionGeometryCache geometryCache,
            SectionMeshCache sectionMeshCache,
            RendererUpdateLoop updateLoop,
            RtCore rtCore,
            RtPresentationBridge presentationBridge,
            RendererPresentationController presentation,
            RendererForegroundCoordinator foreground,
            RtTakeoverTelemetry takeoverTelemetry,
            RtFrameEndTelemetry frameEndTelemetry,
            RendererFrameTransactionExecutor frameTransactions,
            RendererCapabilityLifecycle capabilityLifecycle
    ) {
        this.rendererState = Objects.requireNonNull(rendererState, "rendererState");
        this.sceneDatabase = Objects.requireNonNull(sceneDatabase, "sceneDatabase");
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
        this.geometryCache = Objects.requireNonNull(geometryCache, "geometryCache");
        this.sectionMeshCache = Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        this.updateLoop = Objects.requireNonNull(updateLoop, "updateLoop");
        this.rtCore = Objects.requireNonNull(rtCore, "rtCore");
        this.presentationBridge = Objects.requireNonNull(presentationBridge, "presentationBridge");
        this.presentation = Objects.requireNonNull(presentation, "presentation");
        this.foreground = Objects.requireNonNull(foreground, "foreground");
        this.takeoverTelemetry = Objects.requireNonNull(takeoverTelemetry, "takeoverTelemetry");
        this.frameEndTelemetry = Objects.requireNonNull(frameEndTelemetry, "frameEndTelemetry");
        this.frameTransactions = Objects.requireNonNull(frameTransactions, "frameTransactions");
        this.capabilityLifecycle = Objects.requireNonNull(capabilityLifecycle, "capabilityLifecycle");
    }

    static RtFrameEndTelemetry createFrameEndTelemetry() {
        boolean highPerformance = RendererPerformanceMode.highPerformanceDiagnosticsEnabled();
        return new RtFrameEndTelemetry(
                highPerformance ? SMOKE_FRAME_END_LOG_INTERVAL : DEFAULT_FRAME_END_LOG_INTERVAL,
                positiveLongProperty(
                        PIPELINE_LOG_INTERVAL_PROPERTY,
                        highPerformance ? SMOKE_PIPELINE_LOG_INTERVAL : DEFAULT_PIPELINE_LOG_INTERVAL
                ),
                positiveLongProperty(
                        PIPELINE_SLOW_LOG_INTERVAL_PROPERTY,
                        highPerformance ? SMOKE_PIPELINE_SLOW_LOG_INTERVAL : DEFAULT_PIPELINE_SLOW_LOG_INTERVAL
                )
        );
    }

    void resetWorld() {
        nextSuccessorEvidenceLogNanos.set(0L);
    }

    @Override
    public RendererDiagnosticSnapshot diagnosticsSnapshot() {
        /*
         * Capture is consumer-driven. The render loop must not allocate a
         * cross-owner snapshot merely because a frame ended; overlay, smoke,
         * and exceptional diagnostics pay only for the evidence they request.
         */
        return publisher.publish(this::capture);
    }

    @Override
    public RtFrameSnapshot latestRtFrameSnapshot() {
        return rtCore.latestFrameSnapshot();
    }

    @Override
    public RtCore.SectionGenerationState sectionDebugState(SectionKey key) {
        return rtCore.sectionGenerationState(Objects.requireNonNull(key, "key"));
    }

    @Override
    public RtCore.DynamicEntityGenerationState entityDebugState(long entityId) {
        return rtCore.dynamicEntityGenerationState(entityId);
    }

    @Override
    public RtCore.ScenePublicationState publicationDebugState() {
        return rtCore.scenePublicationState();
    }

    @Override
    public RendererCausalityTrace causalityTrace(long traceId) {
        return RtSceneCausalityRecorder.trace(traceId);
    }

    private RendererDiagnosticSnapshot capture(long captureSequence) {
        RtTakeoverBridgeTelemetry.Publication bridge = presentation.bridgePublication();
        return new RendererDiagnosticSnapshot(
                captureSequence,
                System.nanoTime(),
                rendererState.get(),
                updateLoop.latestFrameState(),
                telemetry.frameRateSnapshot(),
                telemetry.latestHardwarePressureSnapshot(),
                telemetry.overlayCompletedFrameAverageFps(),
                telemetry.consumeOverlayWindowLowFps(),
                frameEndTelemetry.timing().snapshot(),
                frameTransactions.latestSnapshot(),
                updateLoop.backlogSnapshot(),
                bridge.telemetry(),
                bridge.ownership(),
                rtCore.summary(),
                rtCore.runtimeActivity(),
                rtCore.latestSharedFrameState(),
                rtCore.sceneReadiness(),
                presentationBridge.summary(),
                presentation.acceptedFrames(),
                presentation.failClosedFrames(),
                presentation.heldFrames(),
                presentation.vanillaFallbackFrames(),
                presentation.sceneSkips()
        );
    }

    void observeFrameStart(boolean tick) {
        telemetry.onFrameStart(tick);
        RendererTelemetry.FrameRateSnapshot frameRate = telemetry.frameRateSnapshot();
        takeoverTelemetry.observeStableActiveFrame(
                currentFrameRate(frameRate),
                frameRate.currentFrameMillis(),
                MinecraftRenderFrameTiming.latest(),
                presentation.bridgePublication().telemetry(),
                frameEndTelemetry.timing().snapshot(),
                rtCore.nativeFrameTiming(),
                rtCore.dynamicGenerationState(),
                rtCore.runtimeActivity(),
                rtCore.sceneReadiness(),
                updateLoop.backlogSnapshot(),
                presentationBridge.summary()
        );
        dumpCausalityAtStableActiveWindow();
    }

    void observeLevelRendererTarget(RenderTarget target) {
        if (target == null || !minecraftGpuInteropProbeLogged.compareAndSet(false, true)) {
            return;
        }
        MinecraftGpuInteropProbe.Result result = MinecraftGpuInteropProbe.capture(target);
        MCVulkanRT.LOGGER.info("minecraft gpu interop probe: {}", result.summary());
        observeOpenGlExternalMemoryCandidate(result);
    }

    long nextObservedFrameEnd() {
        return observedFrameEnds.incrementAndGet();
    }

    void observeRejectedFrameUpdate() {
        skippedInvalidFrameEndAccepts.incrementAndGet();
    }

    boolean shouldLogRtCoreFrameUpdate(RendererFrameUpdate update) {
        if (rtCore.state() != RtCore.State.READY_FOR_SCENE_UPDATES) {
            return false;
        }
        if (!update.hasChanges()) {
            long nextFrameEnd = observedFrameEnds.get() + 1L;
            return nextFrameEnd % UPDATE_LOG_INTERVAL == 0L && rtCore.sceneReadiness().hasPendingRtBuilds();
        }
        RendererFrameCommitPlan commitPlan = update.commitPlan();
        if (!commitPlan.hasSectionAccelerationWork() && !update.hasDynamicContent()) {
            return false;
        }
        long logged = loggedRtCoreFrameUpdates.incrementAndGet();
        return logged <= INITIAL_UPDATE_LOGS || logged % UPDATE_LOG_INTERVAL == 0L;
    }

    void runFrameEndDiagnostics(long frameEnds) {
        maybeLogSuccessorGenerationEvidence();
        maybeLogRtRuntimeActivity(frameEnds);
        takeoverTelemetry.observeTrace(rtCore.runtimeActivity().frameDispatches());
        maybeLogRtFrameSnapshot();
        maybeRunOpenGlExternalMemoryInteropProbe();
        maybeLogMinecraftGpuInteropFallbackProbe(frameEnds);
        capabilityLifecycle.maybeStart(frameEnds);
    }

    void finishFrameEnd(long frameEnds, long totalNanos) {
        maybeLogFrameEndTiming(frameEnds, totalNanos);
        maybeLogPipelineStatus(frameEnds);
    }

    private void maybeLogSuccessorGenerationEvidence() {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        long due = nextSuccessorEvidenceLogNanos.get();
        if (now < due || !nextSuccessorEvidenceLogNanos.compareAndSet(due, now + 1_000_000_000L)) {
            return;
        }
        RendererViewState view = foreground.latestRendererView();
        PackedSectionMembership visible = view.visibleSectionMembership();
        Set<SectionKey> committed = foreground.committedFrontSectionKeys();
        Set<SectionKey> priority = foreground.successorPrioritySectionKeys();
        Set<SectionKey> renderable = sectionMeshCache.snapshotKnownRenderableSections().sectionKeys();
        Set<SectionKey> pendingCpu = updateLoop.snapshotPendingTerrainSectionKeys();
        NativeTerrainOwnership nativeOwnership = rtCore.nativeTerrainOwnership();
        RtCore.SharedFrameState shared = rtCore.latestSharedFrameState();
        MCVulkanRT.LOGGER.warn(
                "rt successor generation evidence: recorderEnabled={}, replacementFrames={}, committedFrame={}, viewRevision={}, visible={}, committed={}@{}, buildTarget={}@{}, resolvedEmpty={}, residentSections={}/{}, renderable={}/{}, pendingCpu={}/{}, native{authority={}/{}, source={}/{}, queued={}/{}, recording={}/{}, gpu={}/{}, active={}/{}, bound={}/{}}, shared{available={}, frame={}, viewRevision={}, sections={}/{}}",
                RtSceneCausalityRecorder.enabled(),
                presentation.currentWorldAcceptedFrames(),
                presentation.hasCommittedFrame(),
                view.revision(),
                visible.size(),
                committed.size(), foreground.committedFrontViewRevision(),
                priority.size(), foreground.activeBuildGenerationViewRevision(),
                foreground.resolvedEmptySuccessorSectionCount(),
                sceneDatabase.residentSectionCount(), sceneDatabase.residentSectionCapacityLimit(),
                RendererForegroundCoordinator.overlapCount(visible, renderable), renderable.size(),
                RendererForegroundCoordinator.overlapCount(visible, pendingCpu), pendingCpu.size(),
                RendererForegroundCoordinator.overlapCount(visible, nativeOwnership.authoritativeForegroundSectionKeys()), nativeOwnership.authoritativeForegroundSectionKeys().size(),
                RendererForegroundCoordinator.overlapCount(visible, nativeOwnership.sourceSectionKeys()), nativeOwnership.sourceSectionKeys().size(),
                RendererForegroundCoordinator.overlapCount(visible, nativeOwnership.queuedSectionKeys()), nativeOwnership.queuedSectionKeys().size(),
                RendererForegroundCoordinator.overlapCount(visible, nativeOwnership.recordingSectionKeys()), nativeOwnership.recordingSectionKeys().size(),
                RendererForegroundCoordinator.overlapCount(visible, nativeOwnership.gpuInFlightSectionKeys()), nativeOwnership.gpuInFlightSectionKeys().size(),
                RendererForegroundCoordinator.overlapCount(visible, nativeOwnership.activeSectionKeys()), nativeOwnership.activeSectionKeys().size(),
                RendererForegroundCoordinator.overlapCount(visible, nativeOwnership.boundSectionKeys()), nativeOwnership.boundSectionKeys().size(),
                shared.available(), shared.frameStateSequence(), shared.viewState().revision(),
                RendererForegroundCoordinator.overlapCount(visible, shared.sectionKeys()), shared.sectionKeys().size()
        );
    }

    private void dumpCausalityAtStableActiveWindow() {
        if (!RtSceneCausalityRecorder.enabled()) {
            return;
        }
        RtTakeoverTelemetry.Snapshot snapshot = takeoverTelemetry.snapshot();
        if (snapshot.stableLowFpsWindowFrames() < 8 || snapshot.stableLowFpsSampleMillis() < 0L) {
            return;
        }
        RtSceneCausalityRecorder.dumpOnce(
                "stableActiveWindow:lowFps=" + snapshot.stableLowFps()
                        + ",samples=" + snapshot.stableLowFpsWindowFrames(),
                updateLoop.latestFrameState().sequence()
        );
    }

    private void maybeLogFrameEndTiming(long frameEnds, long totalNanos) {
        var decision = frameEndTelemetry.frameEndLogGate().evaluate(
                frameEnds,
                totalNanos >= FRAME_END_SLOW_NANOS
        );
        if (decision.shouldLog()) {
            MCVulkanRT.LOGGER.info(
                    "rt frame-end timing: reason={}, slowFrameSamples={}, {}",
                    decision.reason(),
                    decision.slowFrameSamples(),
                    frameEndTelemetry.timing().snapshot().asLogFragment()
            );
        }
    }

    private void maybeLogMinecraftGpuInteropFallbackProbe(long frameEnds) {
        if (frameEnds < GPU_INTEROP_FALLBACK_FRAME_ENDS || minecraftGpuInteropProbeLogged.get()
                || !minecraftGpuInteropFallbackProbeLogged.compareAndSet(false, true)) {
            return;
        }
        if (minecraftGpuInteropProbeLogged.compareAndSet(false, true)) {
            MinecraftGpuInteropProbe.Result result = MinecraftGpuInteropProbe.capture();
            MCVulkanRT.LOGGER.info("minecraft gpu interop probe: {}", result.summary());
            observeOpenGlExternalMemoryCandidate(result);
        }
    }

    private void observeOpenGlExternalMemoryCandidate(MinecraftGpuInteropProbe.Result result) {
        if (result != null && result.presentationPath().openGlExternalMemoryCandidate()) {
            openGlExternalMemoryInteropCandidate.set(true);
            maybeRunOpenGlExternalMemoryInteropProbe();
        }
    }

    private void maybeRunOpenGlExternalMemoryInteropProbe() {
        if (!openGlExternalMemoryInteropCandidate.get()
                || rtCore.state() != RtCore.State.READY_FOR_SCENE_UPDATES) {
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
        if (logged <= INITIAL_FRAME_SNAPSHOT_LOGS || logged % FRAME_SNAPSHOT_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info("rt frame snapshot ready: {}", snapshot.asLogFragment());
        }
    }

    private void maybeLogRtRuntimeActivity(long frameEnds) {
        if (frameEnds > INITIAL_RUNTIME_ACTIVITY_LOGS && frameEnds % RUNTIME_ACTIVITY_LOG_INTERVAL != 0L) {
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
        boolean pendingMilestone = activity.pendingFrame()
                && pendingPolls > previousPendingPolls
                && (pendingPolls == 1L || pendingPolls % RUNTIME_ACTIVITY_LOG_INTERVAL == 0L)
                && lastLoggedRtRuntimePendingPolls.compareAndSet(previousPendingPolls, pendingPolls);
        if (!dispatchChanged && !pendingMilestone) {
            return;
        }
        long logged = loggedRtRuntimeActivity.incrementAndGet();
        if (pendingMilestone || logged <= INITIAL_RUNTIME_ACTIVITY_LOGS
                || logged % RUNTIME_ACTIVITY_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info("rt runtime dispatch active: {}", activity.asLogFragment());
        }
    }

    private void maybeLogPipelineStatus(long frameEnds) {
        if (RendererPerformanceMode.highPerformanceDiagnosticsEnabled()
                && frameEnds != 1L
                && presentationBridge.failureCount() == 0L) {
            return;
        }
        var decision = frameEndTelemetry.pipelineStatusLogGate().evaluate(
                frameEnds,
                telemetry.slowFrameCount(),
                presentationBridge.failureCount()
        );
        if (!decision.shouldLog()) {
            return;
        }
        rtCore.refreshDiagnosticSummary();
        RendererTelemetry.FrameRateSnapshot frameRate = telemetry.frameRateSnapshot();
        String message =
                "rt pipeline status: reason={}, frameEnds={}, {}, skippedInvalidFrameEndAccepts={}, telemetry={}, geometry={}, updateLoop={}, rtCore={}, {}, {}, {}, presentation={}, timing={}, mcFrameTiming={}, mcFramePacing={}, {}, {}";
        Object[] args = {
                decision.reason(), frameEnds, frameRate.asLogFragment(), skippedInvalidFrameEndAccepts.get(),
                telemetry.summary(), geometryCache.summary(), updateLoop.summary(), rtCore.summary().asLogFragment(),
                rtCore.sceneReadiness().asLogFragment(), updateLoop.backlogSnapshot().asLogFragment(),
                rtCore.runtimeActivity().asLogFragment(), presentationBridge.summary().asLogFragment(),
                frameEndTelemetry.timing().snapshot().asLogFragment(), MinecraftRenderFrameTiming.summary(),
                MinecraftFramePacingPolicy.summary(), presentation.bridgePublication().ownership().asLogFragment(),
                ownershipChainSnapshot().asLogFragment()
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
        NativeTerrainOwnership nativeOwnership = rtCore.nativeTerrainOwnership();
        Set<ChunkKey> visiblePins = scene.visibleChunkPins();
        Set<ChunkKey> streamingPins = scene.streamingChunkPins();
        Set<SectionKey> foregroundKeys = cpu.foregroundSectionKeys();
        return new OwnershipChainSnapshot(
                scene.asLogFragment(),
                classify(scene.residentSectionKeys(), visiblePins, streamingPins, foregroundKeys),
                classify(cpu.pendingSectionKeys(), visiblePins, streamingPins, foregroundKeys),
                classify(cpu.cachedMeshSectionKeys(), visiblePins, streamingPins, foregroundKeys),
                classify(cpu.knownRenderableSectionKeys(), visiblePins, streamingPins, foregroundKeys),
                classify(nativeOwnership.sourceSectionKeys(), visiblePins, streamingPins, foregroundKeys),
                classify(nativeOwnership.queuedSectionKeys(), visiblePins, streamingPins, foregroundKeys),
                classify(nativeOwnership.recordingSectionKeys(), visiblePins, streamingPins, foregroundKeys),
                classify(nativeOwnership.gpuInFlightSectionKeys(), visiblePins, streamingPins, foregroundKeys),
                classify(nativeOwnership.activeSectionKeys(), visiblePins, streamingPins, foregroundKeys),
                classify(nativeOwnership.boundSectionKeys(), visiblePins, streamingPins, foregroundKeys),
                nativeOwnership.authoritativeForegroundSectionKeys().size(),
                cpu.pendingBridgeChunkKeys().size()
        );
    }

    private static SectionOwnershipCounts classify(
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
            if (visible && streaming) both++;
            else if (visible) visibleOnly++;
            else if (streaming) streamingOnly++;
            else evictable++;
            if (foregroundKeys.contains(key)) foreground++;
        }
        return new SectionOwnershipCounts(keys.size(), evictable, visibleOnly, streamingOnly, both, foreground);
    }

    private static double currentFrameRate(RendererTelemetry.FrameRateSnapshot frameRate) {
        try {
            return Double.parseDouble(frameRate.currentFps());
        } catch (NumberFormatException ignored) {
            return 0.0D;
        }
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

    private record SectionOwnershipCounts(
            int total, int evictable, int visibleOnly, int streamingOnly, int bothPinned, int foreground
    ) {
        private SectionOwnershipCounts {
            if (total < 0 || evictable < 0 || visibleOnly < 0 || streamingOnly < 0
                    || bothPinned < 0 || foreground < 0
                    || evictable + visibleOnly + streamingOnly + bothPinned != total
                    || foreground > total) {
                throw new IllegalArgumentException("section ownership counts must form a complete partition");
            }
        }

        String asLogFragment() {
            return total + "(evictable:" + evictable + ",visibleOnly:" + visibleOnly
                    + ",streamingOnly:" + streamingOnly + ",both:" + bothPinned
                    + ",foreground:" + foreground + ')';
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
        String asLogFragment() {
            return sceneSummary + ", ownershipChain{resident=" + resident.asLogFragment()
                    + ", pending=" + pending.asLogFragment() + ", mesh=" + mesh.asLogFragment()
                    + ", renderable=" + renderable.asLogFragment() + ", nativeSource=" + nativeSource.asLogFragment()
                    + ", nativeQueued=" + nativeQueued.asLogFragment() + ", nativeRecording=" + nativeRecording.asLogFragment()
                    + ", nativeGpu=" + nativeGpu.asLogFragment() + ", nativeActive=" + nativeActive.asLogFragment()
                    + ", nativeBound=" + nativeBound.asLogFragment() + ", nativeForeground=" + nativeAuthoritativeForeground
                    + ", pendingBridgeChunks=" + pendingBridgeChunks + '}';
        }
    }
}
