package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.diagnostics.RenderCosts;
import top.ceroxe.mcvulkanrt.diagnostics.SpatialLightingDiagnostics;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.*;

/** Native Minecraft image plus the V4 direct-light model executed by RTXPT. */
public final class TerrainRenderer implements TerrainBridge.Sink {
    private static final Set<NativeLightingPlan.Signal> SIGNALS=Set.of(NativeLightingPlan.Signal.DIRECT_GAIN);
    // Static, held and dropped sources use the same native lightmap response.
    private static final NativeLightingStyle STYLE=new NativeLightingStyle(
            NativeLightingStyle.AdditionMode.HOST_RESPONSE_RATIO_V1,0,0,0,0,1,1,1,0,255,1);
    private static volatile long deliveredFrames,tracedFrames;
    private static volatile int shadowWidth,shadowHeight,featureParts;
    private static volatile String activeGpuName;
    private static volatile String runtimeDescription="原生底图＋RTXPT 光照，等待场景";
    private static volatile double gpuMilliseconds;
    private static long nextSession;
    public record FeatureBounds(int parts,int vertices,double minX,double minY,double minZ,
                                double maxX,double maxY,double maxZ,long geometryHash) {}
    private static volatile FeatureBounds featureBounds=new FeatureBounds(0,0,0,0,0,0,0,0,0);
    public static long deliveredFrames(){return deliveredFrames;}
    public static long tracedFrames(){return tracedFrames;}
    public static long reusedFrames(){return 0;}
    public static int shadowWidth(){return shadowWidth;}
    public static int shadowHeight(){return shadowHeight;}
    public static int featureParts(){return featureParts;}
    private static volatile int featureShadowParts;
    public static int featureShadowParts(){return featureShadowParts;}
    public static int handParts(){return 0;}
    public static FeatureBounds featureBounds(){return featureBounds;}
    public static String activeGpuName(){return activeGpuName;}
    public static String runtimeDescription(){return runtimeDescription;}
    public static double gpuMilliseconds(){return gpuMilliseconds;}
    public static String pipelineStatistics(){return "RTXPT native lighting: traced="+tracedFrames+", delivered="+deliveredFrames;}

    private final NativeLightingPresenter presenter=new NativeLightingPresenter();
    private final MinecraftScene scene=new MinecraftScene();
    private final SparseLightingPublisher sources=new SparseLightingPublisher();
    private final LightingOwner api=new LightingOwner(Boolean.parseBoolean(System.getProperty("mcvulkanrt.asyncLighting","true")));
    private final boolean batchLighting=Boolean.parseBoolean(System.getProperty("mcvulkanrt.batchLighting","true"));
    private final Duration timeout=Duration.ofMillis(Math.clamp(Long.getLong("mcvulkanrt.timeoutMs",2000L),50L,30_000L));
    private final NativeLightingReconstruction reconstruction=NativeLightingReconstruction.NONE;
    private Renderer renderer;
    private NativeLightingControl lighting;
    private SparseLightingControl sparse;
    private RtxptAccess diagnostics;
    private RtxptDiagnostics.Monitor snapshotMonitor;
    private RtxptDiagnostics.GpuMonitor gpuMonitor;
    private RtxptDiagnostics.Level diagnosticLevel;
    private NativeLightingPlan plan;
    private long revision,sequence,session,previousTime,lastDiagnostic;
    private int nativeWidth,nativeHeight;
    private boolean presented,executionChecked,protocolAttached;
    private PendingFrame pendingFrame;
    private record DiagnosticCapture(RendererDiagnostics renderer,RenderCosts.NativeSnapshot counters) {}
    private record PreparedSubmission(RenderFrameRequest request,SceneTransaction transaction,
                                      Renderer.FrameSubmissionResult submission,long applyNanos) {}
    private record PendingFrame(TerrainFrame terrain,CameraFrame camera,RenderFrameRequest request,
                                LightingOwner.Work<PreparedSubmission> submission,long attributeGeneration,
                                int width,int height,long started) {}

    public static RendererConfig configuration() {
        // Unified API diagnosticLevel gates collection at runtime, including an initially OFF session.
        return RtxptRenderers.nativeLightingConfiguration().copyBuilder().maxFramesInFlight(2)
                // MC's committed ViewArea contains off-screen shadow contributors as well as
                // visible terrain. Its full RT vertex payload is larger than MC's 28-byte BLOCK format.
                // These are admission ceilings, not reserved allocations or a reason to discard meshes.
                .resources(RendererResourceOptions.medium().withAssetBytes(1024L << 20, 256L << 20, 1280L << 20))
                .cpuFrameReadbackEnabled(false).gpuTimingsEnabled(true).build();
    }
    static RendererConfig configuration(boolean media){return configuration();}
    private void ensureRenderer(NativeLightingPlan requested) {
        if(renderer==null) {
            {
                renderer=RtxptRenderers.openNativeLighting(configuration(),requested);
                lighting=renderer.extension(NativeLightingControl.class).orElseThrow();
                sparse=renderer.extension(SparseLightingControl.class).orElseThrow();
                diagnostics=renderer.extension(RtxptAccess.class).orElseThrow();
                renderer.extension(SceneLightingControl.class).orElseThrow()
                        .lightingContinuity(SceneLightingControl.Continuity.CONTINUOUS);
                lighting.lightingReconstruction(reconstruction);
                session=++nextSession;RenderCosts.sceneSession(session);plan=requested;diagnosticLevel=null;
                RenderCosts.resetProviderGpu();
                MCVulkanRTClient.LOG.info("RTXPT {} native lighting opened: native MC base, V4 classic direct gain, one UNORM8 signal, GI/RR disabled, GPU-only delivery",
                        RenderStatus.RENDERER_VERSION);
            }
        }
        if(!requested.equals(plan)) {
            if(requested.width()!=plan.width() || requested.height()!=plan.height() || requested.signalMask()!=plan.signalMask())
                executionChecked=false;
            lighting.nativeLightingPlan(requested);plan=requested;
        }
        updateDiagnostics();
    }
    private static RtxptDiagnostics.Level requestedDiagnosticLevel() {
        return !RenderCosts.enabled()?RtxptDiagnostics.Level.OFF
                :RenderCosts.deep()?RtxptDiagnostics.Level.DEEP:RtxptDiagnostics.Level.SUMMARY;
    }
    private void updateDiagnostics() {
        var requested=requestedDiagnosticLevel();
        if(requested==diagnosticLevel)return;
        diagnostics.diagnosticLevel(requested);
        snapshotMonitor=requested==RtxptDiagnostics.Level.OFF?null:diagnostics.diagnosticMonitor();
        gpuMonitor=requested==RtxptDiagnostics.Level.OFF?null:diagnostics.diagnosticGpuMonitor();
        if(requested==RtxptDiagnostics.Level.OFF){RenderCosts.clearProtocolMonitor(session);protocolAttached=false;}
        else RenderCosts.nativeMonitor(session,diagnostics.diagnosticMonitor());
        lighting.lightingWorkStatisticsEnabled(requested==RtxptDiagnostics.Level.DEEP);
        // Dispatch decomposition is raw-only; F9 must never disable RR as a side effect.
        lighting.lightingDiagnosticDecompositionEnabled(requested==RtxptDiagnostics.Level.DEEP
                && reconstruction==NativeLightingReconstruction.NONE
                && Boolean.getBoolean("mcvulkanrt.nativeLightingDeepDispatch"));
        diagnosticLevel=requested;lastDiagnostic=0;
        if(requested==RtxptDiagnostics.Level.OFF)gpuMilliseconds=0;
    }
    @Override public boolean presented(){return presented;}
    @Override public void renderHands(TerrainFrame terrain,CameraFrame camera,FeatureGeometry.Frame hands) {
        // MC retains its native hand projection, materials and draw order.
    }
    @Override public void prepareFrame(TerrainFrame terrain,CameraFrame camera) {
        presented=false;
        if(pendingFrame!=null)throw new IllegalStateException("Previous RTXPT frame was not presented");
        try(var scope=RenderCosts.begin(RenderCosts.Stage.WORLD_RT)) {
            if(Boolean.getBoolean("mcvulkanrt.disabled")) {
                if(renderer!=null)close();RenderStatus.disabled();return;
            }
            if(MinecraftLighting.hostResponse()==null){RenderStatus.waiting("等待原生光照");return;}
            // Early returns must still honor OFF; unchanged controls need no owner roundtrip.
            if(renderer!=null && (!batchLighting || diagnosticLevel!=requestedDiagnosticLevel()))api.run(this::updateDiagnostics);
            if(terrain.sections().isEmpty()){RenderStatus.waiting("等待地形网格");return;}
            var featureFrame=FeatureGeometry.snapshot();
            if(!featureFrame.complete()){RenderStatus.waiting("等待完整实体网格");return;}
            long started=System.nanoTime(),now=started;
            var quality=LightingQuality.current();
            int width=ShadowSampling.extent(camera.width,quality),height=ShadowSampling.extent(camera.height,quality);
            if(!presenter.prepare(width,height,camera)){RenderStatus.waiting("等待窗口颜色附件就绪");return;}
            DynamicLightBuffer dynamic;
            List<SparseLightSource> blocks,dynamicSources;
            if(!scene.poll(terrain,featureFrame)){RenderStatus.waiting("等待纹理");return;}
            SceneTransaction transaction;
            try(var sync=RenderCosts.begin(RenderCosts.Stage.SCENE_SYNC);
                var phase=RenderCosts.deep()?new RenderPhaseEvent("native-lighting-scene-sync"):null) {
                transaction=scene.synchronize(terrain,featureFrame,phase,revision);
                featureParts=scene.featureParts();featureShadowParts=scene.featureShadowParts();featureBounds=scene.bounds();
            }
            try(var lights=RenderCosts.begin(RenderCosts.Stage.BLOCK_LIGHTS)) {
                blocks=Boolean.getBoolean("mcvulkanrt.localLightsDisabled")||Boolean.getBoolean("mcvulkanrt.blockLightsDisabled")
                        ?List.of():ClientBlockLights.sparseSources(scene.lightRange(),now);
            }
            try(var lights=RenderCosts.begin(RenderCosts.Stage.DYNAMIC_LIGHTS)) {
                dynamic=ClientDynamicLights.capture(scene.lightRange());dynamicSources=dynamic.sparseSources(scene.lightRange());
            }
            var requested=directPlan(width,height,dynamic.moonDirection());
            presenter.initialize();
            activeGpuName=com.mojang.blaze3d.systems.RenderSystem.getDevice().getDeviceInfo().name();
            if(renderer==null) {
                try(var ready=RenderCosts.begin(RenderCosts.Stage.RENDERER_READY)) {api.run(()->ensureRenderer(requested));}
            } else if(!batchLighting)api.run(()->ensureRenderer(requested));
            NativeLightingPublication attributes;
            try(var apply=RenderCosts.begin(RenderCosts.Stage.SCENE_APPLY)) {
                attributes=scene.prepareAttributes();
                if(!batchLighting) {
                    var accepted=api.call(()->sources.apply(sparse,transaction,revision,blocks,dynamicSources));
                    if(accepted!=null) {
                        revision=accepted.revision();scene.accepted();RenderCosts.sceneUpdate(sequence+1,revision,accepted);
                    }
                    api.run(()->{if(attributes!=null)lighting.publishLightingAttributes(attributes);});
                }
            }
            if(shadowWidth!=width || shadowHeight!=height || nativeWidth!=camera.width || nativeHeight!=camera.height) {
                nativeWidth=camera.width;nativeHeight=camera.height;shadowWidth=width;shadowHeight=height;executionChecked=false;
                runtimeDescription="底图 "+nativeWidth+"×"+nativeHeight+" | RTXPT 直射光 "+width+"×"+height+" | 无 GI/RR";
                MCVulkanRTClient.LOG.info("MCVULKANRT_OUTPUT_RESIZE: native={}x{}, lighting={}x{}, V4 compact direct-only",
                        nativeWidth,nativeHeight,width,height);
            }
            RenderFrameRequest request;
            try(var build=RenderCosts.begin(RenderCosts.Stage.REQUEST_BUILD)) {
                var exact=ExactProjectionState.builder(camera.width,camera.height)
                        .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                        .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                        .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                        .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
                request=RenderFrameRequest.builder(++sequence,camera.width,camera.height,CameraState.exactProjection(exact))
                        .minimumSceneRevision(revision).environment(TerrainBridge.environment())
                        .clock(FrameClock.of(now,previousTime==0?0:Math.max(0,now-previousTime))).build();
            }
            previousTime=now;
            RenderCosts.submission(request.sequence());
            LightingOwner.Work<PreparedSubmission> submission;
            long baseRevision=revision;
            boolean measured=RenderCosts.sampled();
            try(var admission=RenderCosts.begin(RenderCosts.Stage.API_DISPATCH)) {
                submission=api.submit(()->{
                    if(!batchLighting)return new PreparedSubmission(request,null,submitCurrent(request),0);
                    ensureRenderer(requested);
                    long applyStarted=measured?System.nanoTime():0;
                    var accepted=sources.apply(sparse,transaction,baseRevision,blocks,dynamicSources);
                    if(attributes!=null)lighting.publishLightingAttributes(attributes);
                    long applyNanos=measured?System.nanoTime()-applyStarted:0;
                    var current=accepted==null?request:request.toBuilder().minimumSceneRevision(accepted.revision()).build();
                    return new PreparedSubmission(current,accepted,submitCurrent(current),applyNanos);
                },measured);
            }
            pendingFrame=new PendingFrame(terrain,camera,request,submission,scene.attributeGeneration(),width,height,started);
        } catch(RuntimeException|LinkageError failure) {
            if(RenderCosts.enabled() && diagnostics!=null) {
                try {lastDiagnostic=0;collectDiagnostics(camera);}catch(RuntimeException|LinkageError captureFailure) {
                    if(captureFailure!=failure)failure.addSuppressed(captureFailure);
                }
            }
            throw failure;
        }
    }
    public static NativeLightingPlan directPlan(int width,int height,NativeLightingPlan.Directional moon) {
        return new NativeLightingPlan(width,height,SIGNALS,0,6,0,STYLE,null,moon)
                .withEncoding(NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8);
    }
    @Override public void render(TerrainFrame terrain,CameraFrame camera) {
        var pending=pendingFrame;
        if(pending==null)return;
        pendingFrame=null;
        if(pending.terrain()!=terrain || pending.camera()!=camera)
            throw new IllegalStateException("RTXPT prepared frame does not match Minecraft opaque pass");
        try {
            completeCurrent(pending);
            tracedFrames++;
            if(presented)deliveredFrames++;
            collectDiagnostics(camera);
            if(presented)RenderStatus.active(terrain.sections().size(),(System.nanoTime()-pending.started())/1_000_000.0);
        } catch(RuntimeException|LinkageError failure) {
            if(RenderCosts.enabled() && diagnostics!=null) {
                try {lastDiagnostic=0;collectDiagnostics(camera);}catch(RuntimeException|LinkageError captureFailure) {
                    if(captureFailure!=failure)failure.addSuppressed(captureFailure);
                }
            }
            throw failure;
        }
    }
    private Renderer.FrameSubmissionResult submitCurrent(RenderFrameRequest request) {
        long deadline=0;
        Renderer.FrameSubmissionResult accepted;
        try(var admission=RenderCosts.begin(RenderCosts.Stage.ADMISSION)) {
            while(true) {
                RenderCosts.admissionPoll();
                var attempt=renderer.trySubmit(request);
                if(attempt instanceof Renderer.FrameSubmitted submitted){accepted=submitted.submission();break;}
                // Cold device creation can precede the first resource deferral.
                // The bounded wait starts when admission actually asks us to retry.
                if(deadline==0)deadline=System.nanoTime()+timeout.toNanos();
                pause(deadline,"RTXPT lighting admission timed out");
            }
        }
        if(!executionChecked) {
            var execution=lighting.nativeLightingExecution();var rr=lighting.lightingReconstruction();
            if(!execution.active() || execution.fullBeautyFrames()!=0 || execution.gridWidth()!=plan.width()
                    || execution.gridHeight()!=plan.height() || execution.actualSignalMask()!=plan.signalMask()
                    || rr.actual()!=reconstruction || (reconstruction==NativeLightingReconstruction.DLSS_RR
                    && (rr.width()!=plan.width() || rr.height()!=plan.height() || !rr.guidesValid())))
                throw new IllegalStateException("RTXPT native lighting execution/RR contract mismatch");
            executionChecked=true;
        }
        return accepted;
    }
    private void completeCurrent(PendingFrame pending) {
        PreparedSubmission prepared;
        try(var join=RenderCosts.begin(RenderCosts.Stage.API_JOIN)) {prepared=LightingOwner.await(pending.submission());}
        RenderFrameRequest request=prepared.request();
        Renderer.FrameSubmissionResult accepted=prepared.submission();
        if(request.sequence()!=pending.request().sequence() || !request.clock().equals(pending.request().clock())
                || accepted.frameSequence()!=request.sequence() || accepted.scheduledSceneRevision()<request.minimumSceneRevision())
            throw new IllegalStateException("Lighting submission sequence/revision/clock mismatch");
        if(prepared.transaction()!=null) {
            revision=prepared.transaction().revision();scene.accepted();RenderCosts.sceneUpdate(request.sequence(),revision,prepared.transaction());
        }
        RenderCosts.state(pending.terrain().sections().size(),scene.residentCount(),featureParts,revision,0);
        RenderCosts.reuse(0,false,false,revision,0);
        var work=pending.submission();
        RenderCosts.ownerWork(work.queued,work.started,work.completed,work.cpu,work.thread,prepared.applyNanos());
        long deadline=System.nanoTime()+timeout.toNanos();
        try(var wait=RenderCosts.begin(RenderCosts.Stage.GPU_WAIT)) {
            while(true) {
                RenderCosts.completionPoll();
                var packet=api.acquire(lighting::acquireLightingFrame);
                if(packet.isPresent()) {
                    var lease=packet.get();var frame=lease.frame();
                    if(frame.sequence()!=accepted.frameSequence() || frame.sceneRevision()!=accepted.scheduledSceneRevision()
                            || frame.width()!=pending.width() || frame.height()!=pending.height()
                            || frame.attributeGeneration()!=pending.attributeGeneration() || !frame.clock().equals(request.clock())) {
                        lease.close();throw new IllegalStateException("Lighting packet sequence/revision/attributes/clock mismatch");
                    }
                    presented=presenter.present(lease);return;
                }
                pause(deadline,"RTXPT lighting packet timed out");
            }
        }
    }
    private static void pause(long deadline,String failure) {
        if(Thread.currentThread().isInterrupted())throw new IllegalStateException("RTXPT lighting interrupted");
        if(System.nanoTime()>=deadline)throw new IllegalStateException(failure);
        long start=RenderCosts.sampled()?System.nanoTime():0;
        FrameWait.pause(50_000);
        if(start!=0)RenderCosts.pause(System.nanoTime()-start,false);
    }
    private void collectDiagnostics(CameraFrame camera) {
        if(!RenderCosts.enabled())return;
        long now=System.nanoTime();
        if(lastDiagnostic!=0 && now-lastDiagnostic<(RenderCosts.deep()?250_000_000L:1_000_000_000L))return;
        lastDiagnostic=now;
        try(var diagnostic=RenderCosts.begin(RenderCosts.Stage.DIAGNOSTIC_STATE)) {
            var captured=api.call(()->{
                if(!protocolAttached){RenderCosts.protocolMonitor(session,diagnostics.protocolMonitor());protocolAttached=true;}
                var state=renderer.diagnostics();
                var gpu=gpuMonitor.poll();
                var counters=new RenderCosts.NativeSnapshot(session,sequence,revision,null,gpu,
                    lighting.lightingWorkStatistics(),lighting.lightingStatisticsCollection(),lighting.lightingAttributeUpdateStatistics(),
                    sparse.sparseLightingStatus(),lighting.lightingReconstruction(),lighting.nativeLightingExecution(),
                    diagnostics.preparationStatistics(),diagnostics.nativePreparationStatistics(),diagnostics.dynamicResourceStatistics(),
                    diagnostics.submitStages(),diagnostics.retainedUpdateTimings(),diagnostics.resourceMaintenance(),diagnostics.resourcePressure(),
                    diagnostics.resourceArenaStatistics(),SpatialLightingDiagnostics.capture(lighting,sparse),diagnostics.uploadMemory(),gpuMonitor.missedScopes());
                return new DiagnosticCapture(state,counters);
            });
            var timing=captured.renderer().frameGpuTiming();gpuMilliseconds=timing.averageTotalNanos()/1_000_000.0;
            RenderCosts.providerGpu(timing);
            RenderCosts.nativeSnapshot(captured.counters(),snapshotMonitor);
            top.ceroxe.mcvulkanrt.diagnostics.CostRecording.state(captured.renderer(),camera);
        }
    }
    @Override public void close() {
        pendingFrame=null;
        RenderCosts.clearProtocolMonitor(session);protocolAttached=false;
        presenter.close();
        if(renderer!=null){api.run(()->{renderer.close();FrameWait.closeCurrentThread();});renderer=null;}
        api.close();
        scene.close();sources.reset();FrameWait.closeCurrentThread();
        lighting=null;sparse=null;diagnostics=null;snapshotMonitor=null;gpuMonitor=null;diagnosticLevel=null;plan=null;
        revision=sequence=previousTime=lastDiagnostic=0;presented=executionChecked=false;nativeWidth=nativeHeight=0;
        featureParts=featureShadowParts=shadowWidth=shadowHeight=0;gpuMilliseconds=0;activeGpuName=null;
        featureBounds=new FeatureBounds(0,0,0,0,0,0,0,0,0);
        runtimeDescription="原生底图＋RTXPT 光照，等待场景";
    }
}
