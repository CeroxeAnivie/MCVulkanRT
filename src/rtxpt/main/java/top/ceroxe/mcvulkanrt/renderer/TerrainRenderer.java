package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.diagnostics.RenderCosts;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.MinecraftRtxptSession;
import top.ceroxe.rt.renderer.rtxpt.RtxptAccess;
import top.ceroxe.rt.renderer.rtxpt.RtxptDiagnostics;

/** Complete RTXPT 3D with one GPU color transfer into Minecraft's native window. */
public final class TerrainRenderer implements TerrainBridge.Sink {
    private static volatile long deliveredFrames, tracedFrames, sceneExports;
    private static volatile RtxptAccess.LightingTimings lightingTimings = new RtxptAccess.LightingTimings(0,0,0,0,0);
    private static volatile RtxptAccess.RetainedUpdateTimings retainedTimings = new RtxptAccess.RetainedUpdateTimings(0,0,0,0,0,0,0,0,0,0,0,0,0,0,0);
    private static volatile RtxptAccess.LightSamplingStatus lightSampling = new RtxptAccess.LightSamplingStatus(RtxptAccess.LightSamplingMode.BACKEND_DEFAULT,0,0,false,0,0,0,0);
    private static volatile RtxptAccess.HistoryActions historyActions = new RtxptAccess.HistoryActions(0,0,0,0,0);
    private static volatile int shadowWidth, shadowHeight, featureParts;
    private static volatile String activeGpuName;
    private static volatile String runtimeDescription = "RTXPT 尚未出帧";
    private static volatile double gpuMilliseconds;
    public static String activeGpuName() { return activeGpuName; }
    public static long deliveredFrames() { return deliveredFrames; }
    public static long tracedFrames() { return tracedFrames; }
    public static long sceneExports() { return sceneExports; }
    public static RtxptAccess.LightingTimings lightingTimings() { return lightingTimings; }
    public static RtxptAccess.RetainedUpdateTimings retainedTimings() { return retainedTimings; }
    public static RtxptAccess.LightSamplingStatus lightSampling() { return lightSampling; }
    public static RtxptAccess.HistoryActions historyActions() { return historyActions; }
    public static long reusedFrames() { return 0; }
    public static int shadowWidth() { return shadowWidth; }
    public static int shadowHeight() { return shadowHeight; }
    public static int featureParts() { return featureParts; }
    public static int handParts() { return 0; }
    public static String pipelineStatistics() { return "RTXPT frames=" + tracedFrames + ", delivered=" + deliveredFrames; }
    public static String runtimeDescription() { return runtimeDescription; }
    public static double gpuMilliseconds() { return gpuMilliseconds; }
    public record FeatureBounds(int parts, int vertices, double minX,double minY,double minZ,double maxX,double maxY,double maxZ,long geometryHash) {}
    private static volatile FeatureBounds featureBounds = new FeatureBounds(0,0,0,0,0,0,0,0,0);
    public static FeatureBounds featureBounds() { return featureBounds; }
    private final RtxptPresenter presenter = new RtxptPresenter();
    private final MinecraftScene scene = new MinecraftScene();
    private long revision, sequence;
    private MinecraftRtxptSession session;
    private Renderer renderer;
    private int outputWidth, outputHeight;
    private boolean failed, reported;
    private boolean diagnosticGpu;
    private static long nextDiagnosticSession;
    private long diagnosticSession, lastNativeDiagnosticPoll;
    private RtxptDiagnostics.Level nativeDiagnosticLevel;
    private boolean presented;
    private long lastStatus;
    private long lastPresentationWarning;
    private SceneTransaction lastTransaction;
    private EnvironmentState previousEnvironment;
    private long lastLightingPollNanos, unreportedSceneExports;
    private RtxptAccess.LightingTimings previousLighting = new RtxptAccess.LightingTimings(0,0,0,0,0);

    public static RendererConfig configuration() {
        var builder = RendererConfig.pathTracedPresentation().copyBuilder()
                .pathTracing(PathTracingOptions.defaults().withQuality(PathTracingQualityOptions.defaults().withLighting(
                        PathTracingQualityOptions.LightSampling.defaults().withInput(PathTracingQualityOptions.LightingInput.SCENE_ANALYTIC))
                        .withPostProcessing(PathTracingQualityOptions.PostProcessing.defaults().withBloom(false))))
                .frameReconstruction(FrameReconstructionOptions.recommended().toBuilder()
                        .quality(FrameReconstructionOptions.Quality.QUALITY).build())
                .gpuTimingsEnabled(RenderCosts.enabled()).frameGeneration(FrameGenerationOptions.disabled())
                .lowLatency(LowLatencyOptions.disabled());
        switch (System.getProperty("mcvulkanrt.reconstruction", "rr").toLowerCase(java.util.Locale.ROOT)) {
            case "rr" -> { }
            case "sr" -> builder.denoising(DenoisingOptions.disabled());
            case "sr-nrd" -> builder.denoising(DenoisingOptions.recommended().toBuilder()
                    .strategy(DenoisingOptions.Strategy.RESPONSIVE).builtInTemporalFallback(false).build());
            case "native" -> builder.frameReconstruction(FrameReconstructionOptions.disabled()).denoising(DenoisingOptions.disabled());
            default -> throw new IllegalArgumentException("Unknown reconstruction mode; use rr, sr, sr-nrd or native");
        }
        return builder.build();
    }
    static RendererConfig configuration(boolean media) { return configuration(); }
    @Override public void prepare() {
        // RTXPT is thread-affine. Its hidden native window is created only when a populated scene exists.
    }
    @Override public void prepareFrame(TerrainFrame terrain, CameraFrame camera) { }
    @Override public void renderHands(TerrainFrame terrain, CameraFrame camera, FeatureGeometry.Frame hands) {
        // Native hand projection differs from the world camera. Preserve Minecraft's hand pass.
    }
    private boolean ensureRenderer() {
        if (failed) return false;
        if (renderer != null) return true;
        try (var scope = RenderCosts.begin(RenderCosts.Stage.RENDERER_READY)) {
            presenter.initialize();
            session = new MinecraftRtxptSession(configuration());
            renderer = session.renderer();
            diagnosticGpu = RenderCosts.enabled();
            diagnosticSession = ++nextDiagnosticSession;
            updateDiagnosticLevel();
            var lighting = renderer.extension(SceneLightingControl.class).orElseThrow();
            if (!lighting.supportsTransparentBackground() || !lighting.supportsContinuousLighting())
                throw new IllegalStateException("RTXPT 7.0.5 must support coverage and continuous scene lighting");
            lighting.transparentBackground();
            lighting.lightingContinuity(SceneLightingControl.Continuity.CONTINUOUS);
            RenderCosts.resetRtxptGpu();
            activeGpuName = com.mojang.blaze3d.systems.RenderSystem.getDevice().getDeviceInfo().name().replace("/PCIe/SSE2", "");
            MCVulkanRTClient.LOG.info("RTXPT {} opened on render thread: direct D3D12 -> GL GPU delivery; retained resource deltas and scalable lights; media disabled", RenderStatus.RENDERER_VERSION);
            return true;
        } catch (RuntimeException | LinkageError failure) {
            failed = true;
            MCVulkanRTClient.LOG.error("RTXPT initialization failed", failure);
            RenderStatus.failed();
            return false;
        }
    }
    @Override public void render(TerrainFrame terrain, CameraFrame camera) {
        presented = false;
        try (var scope = RenderCosts.begin(RenderCosts.Stage.WORLD_RT)) {
            if (Boolean.getBoolean("mcvulkanrt.disabled")) { RenderStatus.disabled(); return; }
            if (terrain.sections().isEmpty()) { RenderStatus.waiting("等待地形网格"); return; }
            var featureFrame = FeatureGeometry.snapshot();
            if (!featureFrame.complete()) { RenderStatus.waiting("等待完整实体网格"); return; }
            if (!scene.poll(terrain, featureFrame)) { RenderStatus.waiting("等待纹理"); return; }
            if (!ensureRenderer()) return;
            long started = System.nanoTime();
            if (outputWidth != camera.width || outputHeight != camera.height) {
                MCVulkanRTClient.LOG.info("MCVULKANRT_OUTPUT_RESIZE: cameraSequence={}, previous={}x{}, request={}x{}",
                        camera.sequence, outputWidth, outputHeight, camera.width, camera.height);
                try (var retire = RenderCosts.begin(RenderCosts.Stage.RETIRE)) {
                    presenter.retire();
                    session.retireSharedFrames();
                }
                outputWidth = camera.width; outputHeight = camera.height;
                lastStatus = 0;
            }
            try (var sync = RenderCosts.begin(RenderCosts.Stage.SCENE_SYNC); var phase = RenderCosts.deep() ? new RenderPhaseEvent("rtxpt-scene-sync") : null) {
                lastTransaction = scene.synchronize(terrain, featureFrame, phase, revision);
                if (lastTransaction != null) {
                    try (var apply = RenderCosts.begin(RenderCosts.Stage.SCENE_APPLY)) {
                        revision = renderer.apply(lastTransaction).acceptedSceneRevision();
                    }
                    scene.accepted();
                    RenderCosts.sceneUpdate(sequence + 1,revision,lastTransaction);
                }
                featureParts = scene.featureParts(); featureBounds = scene.bounds();
            }
            RenderCosts.state(terrain.sections().size(), scene.residentCount(), featureParts, revision, 0);
            RenderFrameRequest request;
            try (var build = RenderCosts.begin(RenderCosts.Stage.REQUEST_BUILD)) {
                request = RenderFrameRequest.builder(++sequence, camera.width, camera.height, camera.rtxptCamera())
                        .minimumSceneRevision(revision).environment(TerrainBridge.environment()).build();
            }
            try (var submit = RenderCosts.begin(RenderCosts.Stage.RTXPT_SUBMIT);
                 var nativeEvent = RenderCosts.deep() ? new top.ceroxe.mcvulkanrt.diagnostics.NativeSubmitEvent(
                         sequence, revision, camera.sequence, camera.width, camera.height) : null) {
                var before = session.host().bridgeTimings();
                var stagesBefore = RenderCosts.enabled() ? session.host().submitStages() : null;
                long submitStarted = stagesBefore == null ? 0 : System.nanoTime();
                var accepted = renderer.submit(request);
                if (stagesBefore != null) RenderCosts.submitExecution(sequence,revision,System.nanoTime()-submitStarted,
                        stagesBefore,session.host().submitStages(),session.host().historyFrame());
                var after = session.host().bridgeTimings();
                long exportsDelta = after.sceneExports()-before.sceneExports();
                sceneExports += exportsDelta;
                unreportedSceneExports += exportsDelta;
                RenderCosts.providerStage(RenderCosts.Stage.RTXPT_SCENE_EXPORT, after.sceneExportNanos()-before.sceneExportNanos(), exportsDelta);
                RenderCosts.providerStage(RenderCosts.Stage.RTXPT_TRANSFORMS, after.transformNanos()-before.transformNanos(), after.transformBatches()-before.transformBatches());
                RenderCosts.providerStage(RenderCosts.Stage.RTXPT_NATIVE_FRAME, after.frameNanos()-before.frameNanos(), after.frames()-before.frames());
                pollLightingTimings(false);
                previousEnvironment=request.environment();lastTransaction=null;
                if (accepted.frameSequence() != sequence) throw new IllegalStateException("RTXPT accepted a different camera frame");
                if(after.frames()==before.frames()) { RenderStatus.waiting("RTXPT 正在准备新帧");return; }
            }
            tracedFrames++;
            var frame = session.sharedFrame(sequence);
            if (!presenter.present(frame)) {
                long now = System.nanoTime();
                if (lastPresentationWarning == 0 || now - lastPresentationWarning > 1_000_000_000L) {
                    var target = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainRenderTarget();
                    MCVulkanRTClient.LOG.warn("MCVULKANRT_PRESENT_SIZE_MISMATCH: sequence={}, cameraSequence={}, request={}x{}, shared={}x{}, target={}x{}, provider={}",
                            sequence, camera.sequence, camera.width, camera.height, frame.width(), frame.height(),
                            target.width, target.height, session.host().presentationStatus());
                    lastPresentationWarning = now;
                }
                RenderStatus.waiting("等待窗口颜色附件"); return;
            }
            lastPresentationWarning = 0;
            deliveredFrames++;
            presented = true;
            RenderStatus.active(terrain.sections().size(), (System.nanoTime() - started) / 1e6);
            if (!reported || System.nanoTime() - lastStatus > 1_000_000_000L) {
                var status = session.host().runtimeStatus();
                var presentation = session.host().presentationStatus();
                shadowWidth = status.renderWidth(); shadowHeight = status.renderHeight();
                runtimeDescription = status.reconstruction() + " | 采样 " + shadowWidth + "×" + shadowHeight
                        + " → 输出 " + presentation.outputWidth() + "×" + presentation.outputHeight()
                        + " | " + (status.sharc() ? "SHaRC" : "无缓存") + " | GPU 单次交接";
                var timing = renderer.diagnostics().frameGpuTiming();
                gpuMilliseconds = timing.averageTotalNanos() / 1e6;
                RenderCosts.rtxptGpu(timing);
                lastStatus = System.nanoTime();
            }
            top.ceroxe.mcvulkanrt.diagnostics.CostRecording.state(renderer, camera);
            pollNativeDiagnostics(false);
            if (!reported) {
                MCVulkanRTClient.LOG.info("MCVULKANRT_RTXPT_FIRST_FRAME: sequence={}, revision={}, sections={}, output={}x{}, runtime={}",
                        sequence, revision, scene.residentCount(), camera.width, camera.height, runtimeDescription);
                reported = true;
            }
        }
    }
    @Override public void captureBackground() {
        // Provider GPU timestamps are fixed at creation. An explicit diagnostic toggle rebuilds
        // the session once; regular gameplay never reconfigures or silently keeps queries running.
        if (renderer != null && diagnosticGpu != RenderCosts.enabled()) close();
        if (renderer != null) updateDiagnosticLevel();
        if (!Boolean.getBoolean("mcvulkanrt.disabled")) presenter.captureBackground();
    }
    @Override public boolean presented() { return presented; }
    private void updateDiagnosticLevel() {
        var requested=!RenderCosts.enabled()?RtxptDiagnostics.Level.OFF:
                RenderCosts.deep()?RtxptDiagnostics.Level.DEEP:RtxptDiagnostics.Level.SUMMARY;
        if(requested!=nativeDiagnosticLevel) {
            session.diagnostics().diagnosticLevel(requested);nativeDiagnosticLevel=requested;
        }
    }
    private void pollNativeDiagnostics(boolean force) {
        if(!RenderCosts.enabled()) return;
        long now=System.nanoTime(),interval=RenderCosts.deep()?250_000_000L:1_000_000_000L;
        if(!force && now-lastNativeDiagnosticPoll<interval) return;
        try(var cost=RenderCosts.begin(RenderCosts.Stage.DIAGNOSTIC_STATE)) {
            RenderCosts.nativeDiagnostics(diagnosticSession,session.diagnostics().diagnosticSnapshot(),session.diagnostics().diagnosticGpuSnapshot());
            lastNativeDiagnosticPoll=now;
        }
    }
    private void pollLightingTimings(boolean force) {
        if (!RenderCosts.enabled()) return;
        long now=System.nanoTime();
        if(!force && lastLightingPollNanos!=0 && now-lastLightingPollNanos<250_000_000L) return;
        var current=session.host().lightingTimings();
        historyActions=session.host().historyActions();
        retainedTimings=session.host().retainedUpdateTimings();
        // Explicit GPU light-stat readback must never enter the presentation/performance loop.
        if (!"1".equals(System.getenv("RTR_RTXPT_LIGHT_STATS"))) lightSampling=session.host().lightSamplingStatus();
        RenderCosts.retainedExecution(sequence, revision, session.host().retainedUpdateMode(), retainedTimings, lightSampling);
        // This delta spans multiple frames; never subtract it from the current frame's self time.
        RenderCosts.lightingExecution(sequence,revision,unreportedSceneExports,
                current.nativeSceneLoads()-previousLighting.nativeSceneLoads(),
                current.committedBatches()-previousLighting.committedBatches(),
                current.recordedUploads()-previousLighting.recordedUploads(),
                current.uploadRecordingNanos()-previousLighting.uploadRecordingNanos(),
                current.historyInvalidations()-previousLighting.historyInvalidations(),current);
        unreportedSceneExports=0;
        previousLighting=current;lightingTimings=current;lastLightingPollNanos=now;
    }
    @Override public void close() {
        Throwable failure = null;
        // Flush the last partial polling interval while the native session still exists.
        try { if(renderer!=null) { pollLightingTimings(true);pollNativeDiagnostics(true); } }
        catch(RuntimeException | LinkageError telemetryFailure) {
            MCVulkanRTClient.LOG.debug("Final RTXPT lighting telemetry unavailable",telemetryFailure);
        }
        try { presenter.close(); } catch (RuntimeException | Error e) { failure = e; }
        try { if (session != null) session.close(); }
        catch (RuntimeException | Error e) { if(failure == null) failure=e; else if(failure!=e) failure.addSuppressed(e); }
        session = null;
        renderer = null; activeGpuName = null;
        scene.close(); featureParts = 0;
        featureBounds = new FeatureBounds(0,0,0,0,0,0,0,0,0);

        revision = sequence = 0;
        outputWidth = outputHeight = 0; shadowWidth = shadowHeight = 0;
        reported = failed = presented = false; runtimeDescription = "RTXPT 尚未出帧"; gpuMilliseconds = 0;
        nativeDiagnosticLevel=null;lastNativeDiagnosticPoll=0;
        lastTransaction=null;previousEnvironment=null;lastLightingPollNanos=unreportedSceneExports=0;
        previousLighting=lightingTimings=new RtxptAccess.LightingTimings(0,0,0,0,0);RenderCosts.resetRtxptGpu();
        retainedTimings=new RtxptAccess.RetainedUpdateTimings(0,0,0,0,0,0,0,0,0,0,0,0,0,0,0);
        lightSampling=new RtxptAccess.LightSamplingStatus(RtxptAccess.LightSamplingMode.BACKEND_DEFAULT,0,0,false,0,0,0,0);
        historyActions=new RtxptAccess.HistoryActions(0,0,0,0,0);
        if(failure instanceof RuntimeException e) throw e;
        if(failure instanceof Error e) throw e;
    }
}
