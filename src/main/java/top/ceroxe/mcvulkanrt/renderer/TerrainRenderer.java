package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

/** Persistent terrain instances; synchronous delivery keeps camera and native depth coherent. */
public final class TerrainRenderer implements TerrainBridge.Sink {
    /**
     * Vulkan device and pipeline construction is independent of Minecraft's render
     * thread. Keep it serialized so a world transition cannot start two native
     * bootstraps against the same driver at once.
     */
    private static final ExecutorService RENDERER_INIT = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "MCVulkanRT-renderer-init");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile long deliveredFrames;
    private static volatile long tracedFrames, reusedFrames;
    private static volatile long earlySubmittedFrames,earlyPresentedFrames,earlyDiscardedFrames;
    public static String pipelineStatistics() {
        return "submitted="+earlySubmittedFrames+", presented="+earlyPresentedFrames+", discarded="+earlyDiscardedFrames;
    }
    private static volatile int shadowWidth, shadowHeight;
    public static long deliveredFrames() { return deliveredFrames; }
    public static long tracedFrames() { return tracedFrames; }
    public static long reusedFrames() { return reusedFrames; }
    public static int shadowWidth() { return shadowWidth; }
    public static int shadowHeight() { return shadowHeight; }
    private final AtlasReader atlas = new AtlasReader();
    private final ShadowPresenter presenter = new ShadowPresenter();
    private final Long2ObjectLinkedOpenHashMap<ResidentMesh> resident = new Long2ObjectLinkedOpenHashMap<>(1024);
    private final Map<MeshLocation, ResidentMesh> locations = new java.util.HashMap<>();
    private long selectionEpoch;
    private final SurfaceVisibility surfaces = new SurfaceVisibility();
    private final FeatureScene features = new FeatureScene();
    private final top.ceroxe.mcvulkanrt.medium.MediumScene media=new top.ceroxe.mcvulkanrt.medium.MediumScene();
    private final FeatureScene hands = new FeatureScene(1L<<49,1L<<45);
    private FeatureGeometry.Frame handFrame,worldFeatureFrame;
    private static volatile int handParts;
    public static int handParts() {return handParts;}
    private final top.ceroxe.mcvulkanrt.lighting.BlockLightTimeline lightTimeline = new top.ceroxe.mcvulkanrt.lighting.BlockLightTimeline();
    private static volatile int featureParts;
    public static int featureParts() { return featureParts; }
    public record FeatureBounds(int parts, int vertices, double minX,double minY,double minZ,double maxX,double maxY,double maxZ,long geometryHash) {}
    private static volatile FeatureBounds featureBounds=new FeatureBounds(0,0,0,0,0,0,0,0,0);
    public static FeatureBounds featureBounds() { return featureBounds; }
    private java.util.List<ResourceData> frameData = java.util.List.of();
    // Keep recent turns resident instead of repeatedly converting/uploading entire cliff faces.
    // Only EXTRA offscreen geometry uses this budget; required visible geometry is never dropped.
    private final long offscreenCacheBytes = Math.clamp(Long.getLong("mcvulkanrt.offscreenCacheMiB", 16L), 0L, 128L) * 1024 * 1024;
    private static final long CACHE_GRACE_NS = 3_000_000_000L;
    private Renderer renderer;
    private VulkanFrameInterop interop;
    private CompletableFuture<Renderer> rendererOpening;
    private RendererOpening rendererOpeningGate;
    private Throwable rendererOpenFailure;
    private long rendererOpenStarted;
    private long revision, sequence, atlasRevision = -1;
    private long lightRevision = -1;
    private java.util.List<ResourceData> lightData = java.util.List.of();
    private BlockLightIndex.SectionRange receiverLightRange, uploadedLightRange;
    private boolean lightsDisabled;
    private boolean lightCaptureComplete;
    private boolean reported;
    private CameraFrame lastCamera;
    private long lastRevision = -1;
    private EnvironmentState lastEnvironment;
    private DistanceFogState lastFog;
    private LightmapState lastLightmap;
    private java.util.List<ResourceData> lastLights;
    private boolean preparingFrame;
    private PendingGpu pendingGpu;
    private record PendingGpu(FrameDelivery.SubmittedGpuFrame submitted,TerrainFrame terrain,CameraFrame camera,
            FeatureGeometry.Frame features,LightingQuality.Settings quality,EnvironmentState environment,
            DistanceFogState fog,LightmapState lightmap,java.util.List<ResourceData> lights,long revision,
            long mediumRevision,long blockLightRevision,long started) {}
    private final Duration timeout = Duration.ofMillis(Math.clamp(Long.getLong("mcvulkanrt.timeoutMs", 2000L), 50L, 30_000L));

    public static RendererConfig configuration() {
        return configuration(true);
    }
    static RendererConfig configuration(boolean media) {
        return RendererConfig.builder().sceneShaders(ShadowShaders.program(media)).maxFramesInFlight(2)
                .temporalRendering(TemporalRenderingOptions.disabled()).build();
    }

    @Override public void prepare() {
        if (!Boolean.getBoolean("mcvulkanrt.disabled")) ensureRenderer();
    }

    @Override public void prepareFrame(TerrainFrame terrain,CameraFrame camera) {
        if(Boolean.getBoolean("mcvulkanrt.disabled")||Boolean.getBoolean("mcvulkanrt.serialFrameDelivery")) return;
        preparingFrame=true;
        try(var owned=NativeTraversalScope.open()) {
            discardPending();
            renderOwned(terrain,camera);
        } finally {preparingFrame=false;}
    }

    @Override public void render(TerrainFrame terrain, CameraFrame camera) {
        try(var owned=NativeTraversalScope.open()) { renderOwned(terrain,camera); }
    }
    @Override public void renderHands(TerrainFrame terrain,CameraFrame camera,FeatureGeometry.Frame frame) {
        if(frame.parts().isEmpty() || worldFeatureFrame==null) return;
        handFrame=frame;
        try(var owned=NativeTraversalScope.open()) {renderOwned(terrain,camera);}
        finally {handFrame=null;}
    }
    private void renderOwned(TerrainFrame terrain,CameraFrame camera) {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(handFrame==null?top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.WORLD_RT:top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.HAND_RT)) {
        presenter.retire();
        if (Boolean.getBoolean("mcvulkanrt.disabled")) { RenderStatus.disabled(); return; }
        if (!ensureRenderer()) return;
        if(preparingFrame&&interop==null) return;
        if(!preparingFrame&&pendingGpu!=null) {
            var pending=pendingGpu;
            var currentFeatures=FeatureGeometry.snapshot();
            if(handFrame==null&&pending.terrain==terrain&&pending.camera.sameView(camera)
                    &&pending.features.equals(currentFeatures)&&pending.quality.equals(LightingQuality.current())
                    &&pending.environment.equals(TerrainBridge.environment())&&pending.fog.equals(TerrainBridge.fog())
                    &&pending.lightmap==NativeLightmap.current()&&pending.mediumRevision==top.ceroxe.mcvulkanrt.medium.MediumWorld.revision()
                    &&pending.blockLightRevision==ClientBlockLights.index().revision()) {
                pendingGpu=null;
                try {
                    if(!FrameDelivery.presentGpu(interop,pending.submitted,presenter::present,presenter::retire)) {
                        RenderStatus.waiting("等待窗口颜色附件就绪");return;
                    }
                    deliveredFrames++;tracedFrames++;
                    earlyPresentedFrames++;
                    long currentSequence=pending.submitted.accepted().frameSequence();
                    if(currentSequence<=8||(currentSequence&63L)==0) top.ceroxe.mcvulkanrt.RenderGpuTimingEvent.record(renderer,currentSequence);
                    lastCamera=camera;lastRevision=pending.revision;lastEnvironment=pending.environment;
                    lastFog=pending.fog;lastLightmap=pending.lightmap;lastLights=pending.lights;
                    RenderStatus.active(terrain.sections().size(),(System.nanoTime()-pending.started)/1e6);
                    if(!reported) {
                        MCVulkanRTClient.LOG.info("First RT terrain delivered: sequence={}, revision={}, sections={}, native={}x{}, shadow={}x{}, overlapped=true",
                                currentSequence,revision,resident.size(),camera.width,camera.height,shadowWidth,shadowHeight);
                        reported=true;
                    }
                    return;
                } catch(InterruptedException interrupted) {
                    Thread.currentThread().interrupt();throw new IllegalStateException("RT frame interrupted",interrupted);
                }
            }
            discardPending();
        }
        if (terrain.sections().isEmpty()) { RenderStatus.waiting("等待地形网格"); return; }
        var featureFrame=handFrame==null?FeatureGeometry.snapshot():worldFeatureFrame;
        if(handFrame==null) worldFeatureFrame=featureFrame;
        if (!featureFrame.complete()) { RenderStatus.waiting("等待完整实体网格"); return; }
        var atlasFrame=featureFrame;
        if(handFrame!=null) {
            var combined=new java.util.ArrayList<>(featureFrame.parts());combined.addAll(handFrame.parts());
            atlasFrame=new FeatureGeometry.Frame(featureFrame.x(),featureFrame.y(),featureFrame.z(),combined,featureFrame.complete()&&handFrame.complete());
        }
        if (!atlas.poll(terrain,atlasFrame)) { RenderStatus.waiting("等待透明纹理"); return; }
        long started = System.nanoTime();
        if(!top.ceroxe.mcvulkanrt.medium.MediumWorld.hasSnapshot()) {RenderStatus.waiting("准备介质边界："+top.ceroxe.mcvulkanrt.medium.MediumWorld.pending());return;}
        var quality = LightingQuality.current();
        int width = ShadowSampling.extent(camera.width,quality), height = ShadowSampling.extent(camera.height,quality);
        int outputWidth = Math.multiplyExact(width,4);
        shadowWidth = width; shadowHeight = height;
        presenter.prepareFrame(outputWidth, height);
        try (var phase = new RenderPhaseEvent("scene-sync")) { synchronize(terrain, featureFrame, phase); }
        var qualityData=media.options(LightingOptions.production(quality,handFrame!=null),quality.mediumTransport());
        var environment = TerrainBridge.environment();
        var fog = TerrainBridge.fog();
        var nativeLightmap=NativeLightmap.current();
        top.ceroxe.mcvulkanrt.diagnostics.CostRecording.state(renderer,camera);
        var lights = lights();
        ResourceData dynamic;
        try(var diagnosticDynamic=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.DYNAMIC_LIGHTS)) {dynamic=top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.capture(receiverLightRange).finish(receiverLightRange);}
        ResourceData surfaceData;
        try(var diagnosticSurface=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.SURFACE_DATA)) {surfaceData=surfaces.finish();}
        if (frameData.isEmpty() || frameData.get(0) != lights.getFirst() || frameData.get(1) != surfaceData || frameData.get(2) != dynamic
                || frameData.get(3)!=qualityData) {
            frameData = java.util.List.of(lights.getFirst(), surfaceData, dynamic, qualityData);
        }
        int diagnosticReasons=0;
        if(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.sampled()) {
            diagnosticReasons=(Boolean.getBoolean("mcvulkanrt.disableMaskReuse")?1:0)
                |(ClientBlockLights.index().transitioning()?2:0)|(!camera.sameView(lastCamera)?4:0)
                |(revision!=lastRevision?8:0)|(!environment.equals(lastEnvironment)?16:0)|(!fog.equals(lastFog)?32:0)
                |(nativeLightmap!=lastLightmap?64:0)|(frameData!=lastLights?128:0);
            if(lastLights!=null&&lastLights.size()==4) {
                diagnosticReasons|=(frameData.get(0)!=lastLights.get(0)?1024:0)
                    |(frameData.get(1)!=lastLights.get(1)?2048:0)|(frameData.get(2)!=lastLights.get(2)?4096:0)
                    |(frameData.get(3)!=lastLights.get(3)?8192:0);
            }
            top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.state(terrain.sections().size(),resident.size(),featureParts,revision,top.ceroxe.mcvulkanrt.medium.MediumWorld.revision());
        }
        // Exact inputs only. Native color/depth still render every frame; no stale camera or light approximation.
        try(var diagnosticReuse=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.REUSE_CHECK)) {
        if (!Boolean.getBoolean("mcvulkanrt.disableMaskReuse") && !ClientBlockLights.index().transitioning() && camera.sameView(lastCamera)
                && revision == lastRevision && environment.equals(lastEnvironment) && fog.equals(lastFog)
                && nativeLightmap==lastLightmap
                && frameData == lastLights && (preparingFrame?presenter.cachedAvailable(outputWidth,height):presenter.presentCached(outputWidth, height))) {
            if(preparingFrame) return;
            top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.reuse(diagnosticReasons,true,handFrame!=null,revision,top.ceroxe.mcvulkanrt.medium.MediumWorld.revision());
            reusedFrames++; deliveredFrames++;
            RenderStatus.active(terrain.sections().size(), (System.nanoTime() - started) / 1_000_000.0);
            return;
        }
        }
        top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.reuse(diagnosticReasons==0?256:diagnosticReasons,false,handFrame!=null,revision,top.ceroxe.mcvulkanrt.medium.MediumWorld.revision());
        lastCamera = null;
        long currentSequence;
        RenderFrameRequest request;
        try(var diagnosticRequest=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.REQUEST_BUILD)) {
        var projection = ExactProjectionState.builder(outputWidth, height)
                .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
        currentSequence = ++sequence;
        request = RenderFrameRequest.builder(currentSequence, outputWidth, height,
                CameraState.exactProjection(projection)).minimumSceneRevision(revision)
                .clock(FrameClock.system()).environment(environment).fog(fog).lightmap(nativeLightmap).shaderData(frameData).build();
        }
        try {
            if(preparingFrame) {
                var submitted=FrameDelivery.submitGpu(renderer,interop,request,timeout,presenter::retire);
                pendingGpu=new PendingGpu(submitted,terrain,camera,featureFrame,quality,environment,fog,nativeLightmap,frameData,
                        revision,top.ceroxe.mcvulkanrt.medium.MediumWorld.revision(),ClientBlockLights.index().revision(),started);
                earlySubmittedFrames++;
                return;
            }
            boolean presented = interop == null ? FrameDelivery.present(renderer, request, timeout, presenter::present)
                    : FrameDelivery.presentGpu(renderer, interop, request, timeout, presenter::present, presenter::retire);
            if (!presented) {
                RenderStatus.waiting("等待窗口颜色附件就绪");
                return;
            }
            deliveredFrames++;
            tracedFrames++;
            if (currentSequence <= 8 || (currentSequence & 63L) == 0) top.ceroxe.mcvulkanrt.RenderGpuTimingEvent.record(renderer, currentSequence);
            lastCamera = camera; lastRevision = revision; lastEnvironment = environment; lastFog = fog; lastLightmap=nativeLightmap;lastLights = frameData;
            RenderStatus.active(terrain.sections().size(), (System.nanoTime() - started) / 1_000_000.0);
            if (!reported) {
                MCVulkanRTClient.LOG.info("First RT terrain delivered: sequence={}, revision={}, sections={}, native={}x{}, shadow={}x{}",
                        currentSequence, revision, resident.size(), camera.width, camera.height, width, height);
                reported = true;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("RT frame interrupted", interrupted);
        }
            }
    }

    private void discardPending() {
        var pending=pendingGpu;pendingGpu=null;
        if(pending==null||interop==null) return;
        earlyDiscardedFrames++;
        try {FrameDelivery.presentGpu(interop,pending.submitted,lease->{lease.close();return false;},presenter::retire);}
        catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new IllegalStateException("RT frame interrupted",interrupted);}
    }

    /**
     * Starts native renderer construction once and polls it without blocking the
     * Minecraft render thread. All renderer calls after publication remain on the
     * render thread, preserving the existing frame ordering and presentation path.
     */
    private boolean ensureRenderer() {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.RENDERER_READY)) {
        if (renderer != null) return true;
        if (rendererOpenFailure != null) {
            RenderStatus.failed();
            return false;
        }
        if (rendererOpening == null) {
            var gpuDevice = presenter.enableGpu();
            var base=configuration(top.ceroxe.mcvulkanrt.medium.MediumWorld.enabled());
            var config = gpuDevice == null ? base : base.copyBuilder()
                    .gpuDevice(gpuDevice).cpuFrameReadbackEnabled(false).build();
            var classLoader = Thread.currentThread().getContextClassLoader();
            var gate = new RendererOpening();
            rendererOpeningGate = gate;
            rendererOpenStarted = System.nanoTime();
            final long openStarted = rendererOpenStarted;
            MCVulkanRTClient.LOG.info("RTRendererAPI initialization started asynchronously (GPU delivery={})",
                    presenter.gpuDelivery());
            rendererOpening = CompletableFuture.supplyAsync(() -> {
                var thread = Thread.currentThread();
                var previous = thread.getContextClassLoader();
                if (classLoader != null) thread.setContextClassLoader(classLoader);
                try {
                    return gate.publish(Renderer.open(config));
                } finally {
                    thread.setContextClassLoader(previous);
                }
            }, RENDERER_INIT).whenComplete((opened, failure) -> {
                if (failure != null) {
                    var cause = failure instanceof CompletionException && failure.getCause() != null
                            ? failure.getCause() : failure;
                    MCVulkanRTClient.LOG.error("RTRendererAPI asynchronous initialization failed", cause);
                } else if (opened != null) {
                    MCVulkanRTClient.LOG.info("RTRendererAPI initialization completed in {} ms",
                            (System.nanoTime() - openStarted) / 1_000_000.0);
                }
            });
            RenderStatus.waiting("初始化光追管线");
            return false;
        }
        if (!rendererOpening.isDone()) {
            RenderStatus.waiting("初始化光追管线");
            return false;
        }
        try {
            var opened = rendererOpening.join();
            rendererOpening = null;
            rendererOpeningGate = null;
            if (opened == null) {
                RenderStatus.waiting("等待光追管线");
                return false;
            }
            renderer = opened;
            interop = presenter.gpuDelivery() ? renderer.extension(VulkanFrameInterop.class).orElseThrow() : null;
            if (interop != null && !Boolean.getBoolean("mcvulkanrt.completedFrameDelivery"))
                FrameDelivery.enableQueuedDelivery(renderer);
            MCVulkanRTClient.LOG.info("RTRendererAPI opened: delivery={}, {}",
                    interop == null ? "CPU scoped" : "GPU external image", renderer.health());
            return true;
        } catch (CompletionException failure) {
            rendererOpening = null;
            rendererOpeningGate = null;
            rendererOpenFailure = failure.getCause() == null ? failure : failure.getCause();
            RenderStatus.failed();
            return false;
        }

        }
    }

    private static final class RendererOpening {
        private boolean invalidated;
        private Renderer published;

        synchronized Renderer publish(Renderer candidate) {
            if (invalidated) {
                closeQuietly(candidate);
                return null;
            }
            published = candidate;
            return candidate;
        }

        synchronized void invalidate() {
            invalidated = true;
            if (published != null) {
                closeQuietly(published);
                published = null;
            }
        }

        private static void closeQuietly(Renderer candidate) {
            if (candidate == null) return;
            try { candidate.close(); } catch (RuntimeException ignored) { }
        }
    }

    private void synchronize(TerrainFrame terrain, FeatureGeometry.Frame featureFrame, RenderPhaseEvent phase) {
        var transaction = SceneTransaction.builder(revision + 1);
        boolean changed = false;
        if (atlasRevision != atlas.generation()) {
            transaction.resetScene();
            resident.clear(); locations.clear();
            surfaces.reset();
            features.reset();
            media.reset();
            hands.reset();
            transaction.upsert(MaterialAsset.builder(1).doubleSided(true)
                    .shadingModel(MaterialAsset.ShadingModel.LIGHTMAP_MODULATED).build());
            changed = true;
        }
        try(var diagnosticTerrain=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.TERRAIN_SYNC)) {
        long selectedEpoch=++selectionEpoch;
        surfaces.begin();
        int lightMinX = Integer.MAX_VALUE, lightMinY = lightMinX, lightMinZ = lightMinX;
        int lightMaxX = Integer.MIN_VALUE, lightMaxY = lightMaxX, lightMaxZ = lightMaxX;
        long now = System.nanoTime();
        for (var s : terrain.sections()) {
            ResidentMesh retained = resident.getAndMoveToLast(s.mesh().id);
            if(retained!=null&&retained.selectedEpoch==selectedEpoch) continue;
            if (retained == null) {
                var previous = locations.get(new MeshLocation(s.x(), s.y(), s.z(), s.mesh().layer));
                boolean identical=previous!=null&&s.mesh().sameContent(previous.source.get());
                retained = new ResidentMesh(s, previous, previous == null ? surfaces.allocate() : previous.surfaceKey,
                        identical?previous.visibilityMask:MeshConverter.opaque(s.mesh(),atlas) ? 0x85 : 3);
                // A native recompile replaces content, not the section's renderer identity.
                // Stable IDs let the API reuse unchanged geometry/BLAS and upload only dirty attributes.
                if(!identical) {
                    transaction.upsert(MeshConverter.convert(s.mesh(), atlas, retained.id));
                    phase.meshUploads++;changed=true;
                }
                if (previous != null) {
                    resident.remove(previous.sourceId);
                    phase.meshReplacements++;
                }
                locations.put(retained.location, retained);
                resident.put(s.mesh().id, retained);
                if(retained.instance==null) {
                    transaction.upsert(retained.instance());phase.newInstances++;changed=true;
                }
            }
            retained.selectedEpoch=selectedEpoch;
            retained.lastSeen = now;
            surfaces.select(retained.surfaceKey, s.visibility());
            var bounds = retained.lightRange;
            lightMinX = Math.min(lightMinX, bounds.minX()); lightMinY = Math.min(lightMinY, bounds.minY());
            lightMinZ = Math.min(lightMinZ, bounds.minZ()); lightMaxX = Math.max(lightMaxX, bounds.maxX());
            lightMaxY = Math.max(lightMaxY, bounds.maxY()); lightMaxZ = Math.max(lightMaxZ, bounds.maxZ());
        }
        int featureVertices=0; long featureHash=1;
        double minFeatureX=Double.POSITIVE_INFINITY,minFeatureY=minFeatureX,minFeatureZ=minFeatureX;
        double maxFeatureX=Double.NEGATIVE_INFINITY,maxFeatureY=maxFeatureX,maxFeatureZ=maxFeatureX;
        for(var part:featureFrame.parts()) {
            float[] points=part.vertices().positions();
            featureVertices+=points.length/3;
            for(int i=0;i<points.length;i+=3) {
                double px=featureFrame.x()+(double)points[i],py=featureFrame.y()+(double)points[i+1],pz=featureFrame.z()+(double)points[i+2];
                minFeatureX=Math.min(minFeatureX,px); maxFeatureX=Math.max(maxFeatureX,px);
                minFeatureY=Math.min(minFeatureY,py); maxFeatureY=Math.max(maxFeatureY,py);
                minFeatureZ=Math.min(minFeatureZ,pz); maxFeatureZ=Math.max(maxFeatureZ,pz);
                featureHash=31*featureHash+Float.floatToIntBits(points[i]);
                featureHash=31*featureHash+Float.floatToIntBits(points[i+1]);
                featureHash=31*featureHash+Float.floatToIntBits(points[i+2]);
                int x=(int)Math.floor((featureFrame.x()+(double)points[i])/16);
                int y=(int)Math.floor((featureFrame.y()+(double)points[i+1])/16);
                int z=(int)Math.floor((featureFrame.z()+(double)points[i+2])/16);
                lightMinX=Math.min(lightMinX,x-1); lightMaxX=Math.max(lightMaxX,x+1);
                lightMinY=Math.min(lightMinY,y-1); lightMaxY=Math.max(lightMaxY,y+1);
                lightMinZ=Math.min(lightMinZ,z-1); lightMaxZ=Math.max(lightMaxZ,z+1);
            }
        }
        featureBounds=featureVertices==0 ? new FeatureBounds(0,0,0,0,0,0,0,0,0)
                : new FeatureBounds(featureFrame.parts().size(),featureVertices,minFeatureX,minFeatureY,minFeatureZ,maxFeatureX,maxFeatureY,maxFeatureZ,featureHash);
        // A bounce can cross a section boundary before querying its own +/- one-section light range.
        receiverLightRange = new BlockLightIndex.SectionRange(expand(lightMinX,-1),expand(lightMinY,-1),expand(lightMinZ,-1),
                expand(lightMaxX,1),expand(lightMaxY,1),expand(lightMaxZ,1));
        long offscreenBytes = 0;
        var expired = resident.long2ObjectEntrySet().fastIterator();
        while (expired.hasNext()) {
            var entry = expired.next();
            ResidentMesh retained = entry.getValue();
            if (retained.selectedEpoch==selectedEpoch) continue;
            if (retained.source.get() == null || now - retained.lastSeen > CACHE_GRACE_NS) {
                transaction.removeInstance(retained.id).removeMesh(retained.id); expired.remove(); changed = true;
                phase.meshRemovals++;
                surfaces.release(retained.surfaceKey);
                locations.remove(retained.location, retained);
            } else offscreenBytes += retained.estimatedBytes;
        }
        // Access order keeps the least recently seen assets first. Only the cache
        // is evicted: every mesh required by this frame remains resident.
        var oldest = resident.long2ObjectEntrySet().fastIterator();
        while (offscreenBytes > offscreenCacheBytes && oldest.hasNext()) {
            var entry = oldest.next();
            ResidentMesh retained = entry.getValue();
            if (retained.selectedEpoch==selectedEpoch) continue;
            offscreenBytes -= retained.estimatedBytes;
            locations.remove(retained.location, retained);
            transaction.removeInstance(retained.id).removeMesh(retained.id); oldest.remove(); changed = true;
            phase.meshRemovals++;
            surfaces.release(retained.surfaceKey);
        }
        }
        changed |= features.synchronize(featureFrame, transaction, atlas);
        if(handFrame==null) changed |= media.synchronize(transaction);
        if(handFrame!=null) try(var diagnosticHands=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.HAND_SYNC)) {changed |= hands.synchronize(handFrame,transaction,atlas);}
        handParts=handFrame==null?0:hands.count();
        featureParts=features.count();
        changed |= atlas.publish(transaction);
        if (changed) {
            phase.sceneApplied = true;
            try(var diagnosticApply=top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.SCENE_APPLY)) {revision = renderer.apply(transaction.build()).acceptedSceneRevision();}
            atlasRevision = atlas.generation();
            atlas.accepted();
        }
    }
    private static int expand(int section,int margin) { return (int)Math.clamp((long)section+margin,Integer.MIN_VALUE,Integer.MAX_VALUE); }

    private java.util.List<ResourceData> lights() {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.BLOCK_LIGHTS)) {
        var index = ClientBlockLights.index();
        index.advance(System.nanoTime());
        boolean disabled = Boolean.getBoolean("mcvulkanrt.localLightsDisabled");
        boolean complete = !disabled && ClientBlockLights.pendingChunks() == 0;
        var uploadRange=LightUploadRange.retain(receiverLightRange,uploadedLightRange);
        int reason=(lightRevision!=index.revision()?1:0) | (!java.util.Objects.equals(uploadRange,uploadedLightRange)?2:0)
                | (lightsDisabled!=disabled || lightCaptureComplete!=complete?8:0);
        if (reason!=0) {
            try (var phase = new RenderPhaseEvent("light-upload-build")) {
                phase.reasonMask=reason;
                var packed = lightTimeline.capture(disabled ? new BlockLightIndex() : index,uploadRange,System.nanoTime(),complete);
                lightData = java.util.List.of(packed.data());
                lightRevision = index.revision();
                lightsDisabled = disabled;
                lightCaptureComplete = complete;
                uploadedLightRange = uploadRange;
                phase.payloadBytes = packed.changedBytes();
                phase.selectedLights = packed.sources(); phase.indexedLights = index.sourceCount();
            }
        }
        return lightData;

        }
    }

    private static final class ResidentMesh {
        final long id, sourceId;
        final int surfaceKey;
        final int visibilityMask;
        final MeshLocation location;
        final WeakReference<TerrainMesh> source;
        final long estimatedBytes;
        final AffineTransform transform;
        final BlockLightIndex.SectionRange lightRange;
        SceneInstance instance;
        long lastSeen,selectedEpoch;
        ResidentMesh(TerrainFrame.Section section, ResidentMesh previous, int surfaceKey, int visibilityMask) {
            TerrainMesh mesh = section.mesh();
            this.surfaceKey = surfaceKey;
            this.visibilityMask = visibilityMask;
            sourceId = mesh.id;
            id = previous == null ? sourceId : previous.id;
            if (previous != null && previous.visibilityMask == visibilityMask) {
                instance = previous.instance;
            }
            location = new MeshLocation(section.x(), section.y(), section.z(), mesh.layer);
            transform = new AffineTransform(new float[]{1, 0, 0, location.x, 0, 1, 0, location.y, 0, 0, 1, location.z});
            source = new WeakReference<>(mesh);
            // Match the shader's +/- one-section query around every possible hit position.
            // Actual vertices may extend outside their nominal 16-block section.
            lightRange = new BlockLightIndex.SectionRange(
                    lightSection(location.x, mesh.minX, -1), lightSection(location.y, mesh.minY, -1),
                    lightSection(location.z, mesh.minZ, -1), lightSection(location.x, mesh.maxX, 1),
                    lightSection(location.y, mesh.maxY, 1), lightSection(location.z, mesh.maxZ, 1));
            // Conservative accounting for retained API arrays and GPU geometry;
            // this limits extra offscreen assets, rather than claiming exact VRAM.
            estimatedBytes = mesh.vertexCount * 96L + mesh.indexCount() * 16L;
        }
        SceneInstance instance() {
            if (instance == null) {
                instance = SceneInstance.builder(id, id).transform(transform).visibilityMask(visibilityMask)
                        .renderState(InstanceRenderState.builder().objectMask(surfaceKey).build()).build();
            }
            return instance;
        }
    }
    private static int lightSection(int origin, float local, int margin) {
        // Non-finite custom geometry conservatively selects the full corresponding axis.
        if (!Float.isFinite(local)) return margin < 0 ? Integer.MIN_VALUE : Integer.MAX_VALUE;
        double section = Math.floor((origin + (double)local + margin * .01) / 16.0) + margin;
        return (int)Math.clamp(section, (double)Integer.MIN_VALUE, (double)Integer.MAX_VALUE);
    }
    private record MeshLocation(int x, int y, int z, net.minecraft.client.renderer.chunk.ChunkSectionLayer layer) {}

    @Override public void close() {
        if(pendingGpu!=null) FrameDelivery.abandon(pendingGpu.submitted);
        pendingGpu=null;
        FrameWait.closeCurrentThread();
        var opening = rendererOpeningGate;
        if (opening != null) opening.invalidate();
        rendererOpening = null;
        rendererOpeningGate = null;
        presenter.close();
        if (renderer != null) { renderer.close(); renderer = null; }
        interop = null;
        lastCamera = null; lastLights = null; lastEnvironment = null; lastFog = null;lastLightmap=null; lastRevision = -1;
        receiverLightRange = null; uploadedLightRange = null;
        surfaces.reset(); frameData = java.util.List.of();
        features.reset(); featureParts=0;
        media.reset();
        hands.reset();handFrame=null;worldFeatureFrame=null;handParts=0;
        featureBounds=new FeatureBounds(0,0,0,0,0,0,0,0,0);
        atlas.close(); resident.clear(); locations.clear();selectionEpoch=0; revision = 0; sequence = 0; atlasRevision = -1; lightRevision = -1; lightData = java.util.List.of(); reported = false; rendererOpenFailure = null;
    }
}
