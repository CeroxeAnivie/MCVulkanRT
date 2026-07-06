package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.bridge.MinecraftBridge;
import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.rt.GuardedRtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.RtCore;
import com.mojang.blaze3d.pipeline.RenderTarget;

import java.util.Objects;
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

    private static final long VULKAN_CAPABILITY_PROBE_DELAY_FRAMES = 120L;
    private static final long INITIAL_RTCORE_UPDATE_LOGS = 8L;
    private static final long RTCORE_UPDATE_LOG_INTERVAL = 256L;
    private static final long INITIAL_RT_FRAME_SNAPSHOT_LOGS = 4L;
    private static final long RT_FRAME_SNAPSHOT_LOG_INTERVAL = 128L;
    private static final long INITIAL_PRESENTATION_LOGS = 4L;
    private static final long PRESENTATION_LOG_INTERVAL = 128L;
    private static final String DISABLE_VULKAN_CAPABILITY_PROBE_PROPERTY = "mcvulkanrt.disableVulkanRtCapabilityProbe";

    private final AtomicReference<RendererState> state = new AtomicReference<>(RendererState.NEW);
    private final SceneDatabase sceneDatabase = new SceneDatabase();
    private final RendererTelemetry telemetry = new RendererTelemetry(sceneDatabase);
    private final SectionMaterialCache sectionMaterialCache = new SectionMaterialCache();
    private final SectionGeometryCache sectionGeometryCache = new SectionGeometryCache();
    private final SectionMeshCache sectionMeshCache = new SectionMeshCache();
    private final RtCore rtCore = GuardedRtCore.production();
    private final RtPresentationBridge presentationBridge = new RtPresentationBridge();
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
    private final AtomicLong loggedPresentationFrames = new AtomicLong();
    private final AtomicLong lastLoggedPresentationBlits = new AtomicLong();
    private final AtomicLong lastLoggedPresentationFailures = new AtomicLong();
    private final AtomicLong renderReplacementAttempts = new AtomicLong();
    private final AtomicLong renderReplacementFrames = new AtomicLong();
    private final AtomicLong skippedRenderReplacementDisabled = new AtomicLong();
    private final AtomicLong skippedRenderReplacementMissingSnapshot = new AtomicLong();
    private final AtomicLong skippedRenderReplacementPresentation = new AtomicLong();
    private final AtomicBoolean vulkanCapabilityProbeScheduled = new AtomicBoolean();
    private final AtomicReference<VulkanRtCapabilityProbe.Result> vulkanRtCapability = new AtomicReference<>();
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

    public void onObservedFrameStart(boolean tick) {
        telemetry.onFrameStart(tick);
    }

    public void onObservedLevelFrameState(RendererFrameState frameState) {
        updateLoop.updateFrameState(frameState);
    }

    public void onObservedLevelRendererEnd(RenderTarget mainRenderTarget) {
        presentationBridge.present(mainRenderTarget, rtCore.latestFrameSnapshot());
        maybeLogPresentation();
    }

    public boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        renderReplacementAttempts.incrementAndGet();
        if (!renderReplacementEnabled()) {
            skippedRenderReplacementDisabled.incrementAndGet();
            return false;
        }
        top.ceroxe.mcvulkanrt.renderer.rt.RtFrameSnapshot snapshot = rtCore.latestFrameSnapshot();
        if (snapshot == null) {
            skippedRenderReplacementMissingSnapshot.incrementAndGet();
            return false;
        }
        if (!presentationBridge.present(mainRenderTarget, snapshot)) {
            skippedRenderReplacementPresentation.incrementAndGet();
            maybeLogPresentation();
            return false;
        }
        renderReplacementFrames.incrementAndGet();
        maybeLogPresentation();
        maybeLogRenderReplacementFrame();
        return true;
    }

    public void onObservedFrameEnd() {
        telemetry.onFrameEnd();
        RendererFrameUpdate update = updateLoop.drainFrameUpdates();
        rtCore.acceptFrameUpdate(update);
        if (shouldLogRtCoreFrameUpdate(update)) {
            MCVulkanRT.LOGGER.info("rtcore frame update accepted: {}", rtCore.summary().asLogFragment());
        }
        maybeLogRtFrameSnapshot();
        long frameEnds = observedFrameEnds.incrementAndGet();
        maybeStartDeferredVulkanCapabilityProbe(frameEnds);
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
        probeThread.setPriority(Thread.MIN_PRIORITY);
        vulkanCapabilityProbeThread = probeThread;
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
            String backendSummary = rtCore.summary().backendSummary();
            return nextFrameEnd % RTCORE_UPDATE_LOG_INTERVAL == 0L
                    && backendSummary.contains("pendingSections=")
                    && !backendSummary.contains("pendingSections=0");
        }

        boolean touchesMeshBackend = update.meshResult().builtInBatch() > 0
                || update.meshResult().removedInBatch() > 0
                || update.batch().fullResyncRequested();
        if (!touchesMeshBackend) {
            return false;
        }
        long logged = loggedRtCoreFrameUpdates.incrementAndGet();
        return logged <= INITIAL_RTCORE_UPDATE_LOGS || logged % RTCORE_UPDATE_LOG_INTERVAL == 0L;
    }

    private void maybeLogRtFrameSnapshot() {
        top.ceroxe.mcvulkanrt.renderer.rt.RtFrameSnapshot snapshot = rtCore.latestFrameSnapshot();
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

    private void maybeLogPresentation() {
        RtPresentationBridge.PresentationSummary summary = presentationBridge.summary();
        if (!summary.enabled()) {
            return;
        }

        long failures = summary.failures();
        long previousFailures = lastLoggedPresentationFailures.get();
        if (failures > previousFailures && lastLoggedPresentationFailures.compareAndSet(previousFailures, failures)) {
            MCVulkanRT.LOGGER.warn("rt presentation bridge failure: {}", summary.asLogFragment());
            return;
        }

        if (!summary.hasPresentedFrame()) {
            return;
        }
        long blits = summary.blits();
        long previousBlits = lastLoggedPresentationBlits.get();
        if (blits == previousBlits || !lastLoggedPresentationBlits.compareAndSet(previousBlits, blits)) {
            return;
        }
        long logged = loggedPresentationFrames.incrementAndGet();
        if (logged <= INITIAL_PRESENTATION_LOGS || logged % PRESENTATION_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info("rt presentation frame ready: {}", summary.asLogFragment());
        }
    }

    private void maybeLogRenderReplacementFrame() {
        long frames = renderReplacementFrames.get();
        if (frames <= INITIAL_PRESENTATION_LOGS || frames % PRESENTATION_LOG_INTERVAL == 0L) {
            MCVulkanRT.LOGGER.info(
                    "rt render replacement frame accepted: attempts={}, frames={}, skippedDisabled={}, skippedMissingSnapshot={}, skippedPresentation={}",
                    renderReplacementAttempts.get(),
                    frames,
                    skippedRenderReplacementDisabled.get(),
                    skippedRenderReplacementMissingSnapshot.get(),
                    skippedRenderReplacementPresentation.get()
            );
        }
    }

    private static boolean renderReplacementEnabled() {
        return Boolean.getBoolean(RENDER_REPLACEMENT_ENABLED_PROPERTY);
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
