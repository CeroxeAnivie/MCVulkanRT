package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.Future;
import top.ceroxe.mcvulkanrt.*;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.RtxptRenderers;

/** Persistent chunk scene and current-frame RT lighting; MC retains exact color and depth. */
public final class TerrainRenderer implements TerrainBridge.Sink {
    private static final boolean SPARSE_DIRECT_VISIBILITY = Boolean.getBoolean("mcvulkanrt.sparseDirectVisibility");
    private static final boolean REFINE_RELIEF = !Boolean.getBoolean("mcvulkanrt.disableReliefRefinement");
    // Startup remains nonblocking while native pipelines are created. After startup,
    // retain the exact world/RT pair instead of alternating with unlit world frames.
    private static final long MAX_PRESENTATION_WAIT_NANOS=Duration.ofSeconds(2).toNanos();
    private final java.nio.file.Path runtimeCacheRoot;
    public TerrainRenderer() {
        this(RuntimeCache.root(System.getProperties(), net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath()));
    }
    TerrainRenderer(java.nio.file.Path runtimeCacheRoot) { this.runtimeCacheRoot = Objects.requireNonNull(runtimeCacheRoot); }
    private static volatile long deliveredFrames,tracedFrames,reusedFrames;
    private static volatile int shadowWidth,shadowHeight;
    public static long deliveredFrames(){return deliveredFrames;}
    public static long tracedFrames(){return tracedFrames;}
    public static long reusedFrames(){return reusedFrames;}
    public static int shadowWidth(){return shadowWidth;}
    public static int shadowHeight(){return shadowHeight;}
    private final AtlasReader atlas=new AtlasReader();
    @Override public void atlasesReady() {
        atlas.prepareAtlases(net.minecraft.client.Minecraft.getInstance());
    }
    private final FeatureScene features=new FeatureScene();
    private final ShadowPresenter presenter=new ShadowPresenter();
    private java.util.concurrent.CompletionStage<Void> nativeRetirement = java.util.concurrent.CompletableFuture.completedStage(null);
    private boolean worldResourcesUsed;
    private final RetainedTerrainScene scene=new RetainedTerrainScene();
    private final OpticalTerrainScene optics=new OpticalTerrainScene();
    private final NativeLightSources sources=new NativeLightSources();
    private NativeLightingDriver driver;
    private static final Duration FRAME_TIMEOUT = Duration.ofMillis(
            Math.clamp(Long.getLong("mcvulkanrt.timeoutMs", 2_000L), 50L, 30_000L));
    private long revision,sequence,atlasRevision=-1,lightRevision=-1,attributeGeneration;
    private List<ResourceData> lightData=List.of();
    private NativeLightingHostResponse response;
    private FrameClock previousClock;
    private Pending pending;
    private LightingFrameTiming displayTiming;
    private boolean hasPresented,lightsDisabled,motionHadSources;
    private long motionLightRevision=Long.MIN_VALUE,motionSourceRevision=Long.MIN_VALUE,motionAtlasRevision=Long.MIN_VALUE;
    private long motionSettingsRevision=Long.MIN_VALUE;
    private EnvironmentState lastEnvironment;
    private NativeLightingPlan.Directional lastMoon;
    private float lastRain;
    private ResourceData lastDynamic;
    private NativeLightingHostResponse lastResponse;
    private static final int MAX_RELIGHTS=Math.clamp(Integer.getInteger("mcvulkanrt.stationaryRelights",3),0,6);
    private TerrainFrame litTerrain;
    private CameraFrame litCamera;
    private int relights;
    private long litAt;
    private static final int LEAD=Math.clamp(Integer.getInteger("mcvulkanrt.relightLead",2),0,MAX_RELIGHTS);
    private boolean refreshing;
    private List<DynamicLightBuffer.Source> pendingSources=List.of();
    private TerrainFrame reuseTerrain;
    private CameraFrame reuseCamera;
    private List<DynamicLightBuffer.Source> litSources=List.of();
    private record Pending(TerrainFrame terrain,CameraFrame camera,
        Future<NativeLightingDriver.Packet> future,long started,EnvironmentState environment,ResourceData dynamic,
        boolean movingSources,long sourceRevision,long lightRevision,long atlasRevision,NativeLightingHostResponse response,
        NativeLightingPlan.Directional moon,float rain,long settingsRevision,LightingFrameTiming timing,FeatureShadowMask shadowMask) {
        boolean belongsTo(TerrainFrame terrain, CameraFrame camera) {
            return this.terrain == terrain && this.camera == camera;
        }
    }
    public static RendererConfig configuration() {
        return RtxptRenderers.nativeLightingConfiguration().copyBuilder()
                .resources(RendererResourceOptions.medium().withAssetBytes(1024L<<20,256L<<20,1280L<<20)).build();
    }

    @Override public void warmup(int framebufferWidth,int framebufferHeight){
        if (RenderControl.disabled() || framebufferWidth <= 0 || framebufferHeight <= 0 || driver != null) return;
        ShadowPresenter.precompileSteadyPipelines();
        top.ceroxe.mcvulkanrt.bridge.TerrainDiffuseReceiver.precompileSteadyPipelines();
        driver=new NativeLightingDriver(runtimeCacheRoot);
        int width=ShadowSampling.extent(framebufferWidth),height=ShadowSampling.extent(framebufferHeight);
        var environment=EnvironmentState.neutral();
        var plan=directPlan(width,height,framebufferWidth,framebufferHeight,environment,null,0,true,true,ShadowPresenter.LIGHTING_ENCODING);
        sequence=Math.max(sequence,1);
        attributeGeneration=Math.max(attributeGeneration,1);
        driver.warmup(plan, framebufferWidth, framebufferHeight, nativeRetirement);
    }

    @Override public boolean reportWarmup() {
        if (driver == null || driver.warmupReady()) return false;
        driver.reportStartup();
        return true;
    }

    @Override public boolean startupReady() { return driver != null && driver.warmupReady(); }

    @Override public void prepare(TerrainFrame terrain,CameraFrame camera){
        // The previous native submission is joined at the actual swap boundary by
        // TerrainBridge.allowDisplay(). Don't block the next frame's early preparation;
        // its scene/UI work can overlap the tail of that submission.
        if(RenderControl.disabled())return;
        if(Boolean.getBoolean("mcvulkanrt.disableEarlyRtSubmit"))return;
        if(!readyForFrame(terrain,camera,0)||pending!=null)return;
        prepareFrame(terrain,camera);
    }
    @Override public boolean render(TerrainFrame terrain,CameraFrame camera){
        // MC may render a world without acquiring a surface (minimized, resize or a skipped swap).
        // In that case GlSurface.present never consumed the preceding ordered submission. Drain it
        // before accepting another lease; an already submitted next frame can still overlap the tail.
        if (driver != null && driver.needsDisplayCommit()) {
            if (Boolean.getBoolean("mcvulkanrt.measureGraphics"))
                MCVulkanRTClient.LOG.info("GRAPHICS_SKIPPED_SWAP: camera={}, previousSubmissionPending=true", camera.sequence);
            commitDisplay();
        }
        if(RenderControl.disabled()){
            litTerrain=reuseTerrain=null;litCamera=reuseCamera=null;
            if(pending!=null&&pending.future().isDone()){
                var stale=pending;pending=null;
                driver.discardCompleted(stale.future());
            }
            presenter.resetMotionHistory();
            RenderStatus.disabled();
            return false;
        }
        long deadline=hasPresented?System.nanoTime()+Math.min(FRAME_TIMEOUT.toNanos(),MAX_PRESENTATION_WAIT_NANOS):0;
        if(!readyForFrame(terrain,camera,deadline)){if(!hasPresented)driver.reportStartup();return false;}
        if (pending == null && (reuseTerrain!=terrain||reuseCamera!=camera)) prepareFrame(terrain, camera);
        if (reuseTerrain==terrain && reuseCamera==camera) {
            reuseTerrain=null;reuseCamera=null;
            long started=System.nanoTime();
            if(motionSettingsRevision==RenderSettings.revision() && presenter.relight(camera)) {
                relights++;reusedFrames++;deliveredFrames++;
                RenderStatus.active(scene.size(),(System.nanoTime()-started)/1e6);
                return true;
            }
            litTerrain=null;
            if(pending==null)prepareFrame(terrain,camera);
        }
        if (pending == null) return false;
        var completion=pending.future();
        var timing=pending.timing();
        long waitStart=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        if(timing!=null)timing.waitStart=waitStart;
        boolean ready;
        try {
            ready=awaitPresentation(driver.outputReady(completion),deadline,"current lighting packet");
        } catch (IllegalStateException timeout) {
            if (timeout.getMessage()!=null && timeout.getMessage().startsWith("RTXPT presentation timed out:")) {
                // A shadow-grid change can compile a new native PSO on the
                // first frame. Keep the RTXPT owner alive and let the next
                // frame retry instead of permanently switching the world to
                // vanilla after the presentation guard expires.
                RenderStatus.waiting("等待 RTXPT 光照完成");
                return false;
            }
            throw timeout;
        } finally {
            if(timing!=null)timing.waitEnd=System.nanoTime();
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("shared.traceWait",waitStart);
        }
        if (!ready) {
            if(!hasPresented)driver.reportStartup();
            return false;
        }
        return deliver(camera);
    }
    static boolean awaitPresentation(Future<?> completion,long deadline,String stage){
        if(completion.isDone())return true;
        if(deadline==0)return false;
        if(NativeLightingDriver.awaitWithin(completion,Math.max(0,deadline-System.nanoTime())))return true;
        throw presentationFailure(stage);
    }
    private static IllegalStateException presentationFailure(String stage){
        return new IllegalStateException("RTXPT presentation "+(Thread.currentThread().isInterrupted()?"interrupted":"timed out")+": "+stage);
    }
    private boolean readyForFrame(TerrainFrame terrain,CameraFrame camera,long deadline){
        if(driver==null)return true;
        if(!driver.warmupReady())return false;
        if(refreshing && pending!=null
                && sameStartupRaster(pending.terrain(),pending.camera(),terrain,camera)
                && pending.settingsRevision()==RenderSettings.revision()
                && pending.sourceRevision()==OffscreenTerrain.sourceRevision()
                && pending.atlasRevision()==atlas.generation()
                && pending.lightRevision()==ClientBlockLights.index().revision()
                && nearResponse(pending.response(),MinecraftLighting.hostResponse())
                && compatibleShadowSky(pending.environment(),TerrainBridge.environment())
                && compatibleMoon(pending.moon(),TerrainBridge.moonlight())
            && Math.abs(pending.rain()-TerrainBridge.rainAmount())<.01f){
            ClientDynamicLights.capture(scene.lightRange());
            if(nearSources(litSources,ClientDynamicLights.currentSources(),camera)
                    &&nearSources(pendingSources,ClientDynamicLights.currentSources(),camera)){
                if(relights<MAX_RELIGHTS && System.nanoTime()-litAt<70_000_000L){reuseTerrain=terrain;reuseCamera=camera;}
                return true;
            }
        }
        if(pending!=null&&(pending.settingsRevision()!=RenderSettings.revision()
                ||(!pending.belongsTo(terrain,camera)
                &&(hasPresented||!sameStartupRaster(pending.terrain(),pending.camera(),terrain,camera))))){
            // Retire an abandoned render before submitting another, without
            // ever importing its lighting against a different camera/depth pair.
            if(!awaitPresentation(pending.future(),deadline,"previous lighting packet"))return false;
            var stale=pending;pending=null;
            refreshing=false;reuseTerrain=litTerrain=null;reuseCamera=litCamera=null;
            driver.discardCompleted(stale.future());
        }
        if(!driver.discarding())return true;
        var retired=driver.pollDiscard(deadline==0?0:Math.max(0,deadline-System.nanoTime()));
        if(retired==null){
            if(deadline!=0)throw presentationFailure("previous lighting packet release");
            return false;
        }
        acceptNativePacket(retired);
        return true;
    }
    static boolean sameStartupRaster(TerrainFrame submitted, CameraFrame submittedCamera,
            TerrainFrame current, CameraFrame currentCamera) {
        // The renderer publishes a new frame envelope each time. An unchanged resident
        // snapshot and bit-identical view are still the same terrain/depth inputs.
        return submitted.complete() && current.complete()
                && submitted.sections() == current.sections()
                && submitted.sceneDelta() == current.sceneDelta()
                && submitted.optics() == current.optics()
                && submittedCamera.sameView(currentCamera);
    }
    private boolean canRelight(TerrainFrame terrain,CameraFrame camera){
        if(litTerrain==null||MAX_RELIGHTS==0||OpticalDiagnostics.ENABLED)return false;
        String miss=null;
        if(relights>=MAX_RELIGHTS||System.nanoTime()-litAt>70_000_000L)miss="refresh";
        else if(!camera.sameView(litCamera))miss="camera";
        else if(!sameStartupRaster(litTerrain,litCamera,terrain,camera))miss="terrain";
        else if(OffscreenTerrain.sourceRevision()!=motionSourceRevision||atlas.generation()!=motionAtlasRevision
                ||motionSettingsRevision!=RenderSettings.revision())miss="assets";
        else if(ClientBlockLights.index().revision()!=motionLightRevision)miss="lights";
        else if(!nearResponse(MinecraftLighting.hostResponse(),lastResponse))miss="lightmap";
        else if(!compatibleShadowSky(TerrainBridge.environment(),lastEnvironment)
                ||!compatibleMoon(TerrainBridge.moonlight(),lastMoon)||Math.abs(TerrainBridge.rainAmount()-lastRain)>=.01f)miss="sky";
        else {
            var range=scene.lightRange();
            ClientDynamicLights.capture(range);
            if(!nearSources(litSources,ClientDynamicLights.currentSources(),camera))miss="dynamic";
        }
        if(top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.ENABLED)
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count(miss==null?"relight.hit":"relight."+miss,1);
        return miss==null;
    }
    static boolean nearResponse(NativeLightingHostResponse a,NativeLightingHostResponse b){
        if(a==null||b==null)return false;
        if(a==b)return true;
        float[] x=a.values(),y=b.values();
        if(x.length!=y.length)return false;
        for(int i=0;i<x.length;i++)if(Math.abs(x[i]-y[i])>.035f)return false;
        return true;
    }
    private static boolean distant(DynamicLightBuffer.Source s,CameraFrame c){
        double x=s.x()-c.x(),y=s.y()-c.y(),z=s.z()-c.z();
        return x*x+y*y+z*z>144;
    }
    static boolean nearSources(List<DynamicLightBuffer.Source> a,List<DynamicLightBuffer.Source> b,CameraFrame camera){
        // Entity iteration order is not a stable identity contract. Match the
        // admitted near sources as an unordered set, using the nearest unused
        // source with the same authored level and color.
        var used=new boolean[b.size()];
        int nearA=0,nearB=0;
        for(var u:a)if(!distant(u,camera))nearA++;
        for(var v:b)if(!distant(v,camera))nearB++;
        if(nearA!=nearB)return false;
        for(var u:a){
            if(distant(u,camera))continue;
            double best=Double.POSITIVE_INFINITY;
            int bestIndex=-1;
            double dx=u.x()-camera.x(),dy=u.y()-camera.y(),dz=u.z()-camera.z();
            double allowed=Math.min(.04,(dx*dx+dy*dy+dz*dz)*.0004);
            for(int i=0;i<b.size();i++){
                if(used[i])continue;
                var v=b.get(i);
                if(distant(v,camera)||u.level()!=v.level()||u.rgb()!=v.rgb())continue;
                double x=u.x()-v.x(),y=u.y()-v.y(),z=u.z()-v.z();
                double distance=x*x+y*y+z*z;
                if(distance<best){best=distance;bestIndex=i;}
            }
            if(bestIndex<0||best>allowed)return false;
            used[bestIndex]=true;
        }
        return true;
    }
    private void prepareFrame(TerrainFrame terrain,CameraFrame camera){
        reuseTerrain=null;reuseCamera=null;
        boolean reuse=canRelight(terrain,camera);
        if(reuse && relights<MAX_RELIGHTS-LEAD){reuseTerrain=terrain;reuseCamera=camera;return;}
        if(!reuse){litTerrain=null;litCamera=null;}
        long prepareStart=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        if (driver == null) {
            warmup(camera.width, camera.height);
            driver.reportStartup();
            return;
        }
        // Submit the last terrain removal with an empty emitter snapshot before going idle.
        if(terrain.sections().isEmpty()&&terrain.optics().resident().isEmpty()&&scene.size()==0
                &&scene.parkedCount()==0&&!optics.hasLeaves()){RenderStatus.waiting("等待地形网格");return;}
        worldResourcesUsed = true;
        atlas.ensureAtlases(net.minecraft.client.Minecraft.getInstance());
        if(!features.poll(FeatureGeometry.snapshot(),camera,atlas,terrain))
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("entity.incompleteCapture",1);
        if(!atlas.poll(terrain,features.atlasParts())){RenderStatus.waiting("等待镂空纹理");return;}
        if(MinecraftLighting.hostResponse()==null){RenderStatus.waiting("等待原生光照表");return;}
        long started=System.nanoTime();
        boolean diffuseRequested=opticalDiffuseRequested(terrain);
        int divisor=RenderSettings.SHADOW_SCALE.value();
        boolean pixelAligned=divisor>1 && ShadowSampling.pixelAlignedTransmission(terrain.optics(),diffuseRequested);
        int width=ShadowSampling.extent(camera.width,divisor,pixelAligned);
        int height=ShadowSampling.extent(camera.height,divisor,pixelAligned);
        shadowWidth=width;shadowHeight=height;
        var transaction=SceneTransaction.builder(revision+1);
        boolean reset=atlasRevision!=atlas.generation();
        if(reset){transaction.resetScene();scene.reset();features.resetAssets();response=null;
            transaction.upsert(MaterialAsset.builder(1).doubleSided(false).roughness(SurfaceRoughness.UNSPECIFIED).build());
            transaction.upsert(MaterialAsset.builder(TerrainSurfaceFlags.EMISSIVE_MATERIAL).baseColorRgba8(0xff000000)
                .emissive(new Rgb(1,1,1)).doubleSided(false).build());}
        boolean changed=reset|atlas.publish(transaction);
        changed|=scene.synchronize(terrain,atlas,transaction);changed|=features.synchronize(transaction);
        changed|=optics.synchronize(terrain.optics(),transaction,reset);
        if(changed){var mutation=transaction.build();driver.apply(mutation);revision=mutation.revision();}
        atlas.accepted();atlasRevision=atlas.generation();
        var blocks=blockLights();var range=scene.lightRange();
        var dynamic=ClientDynamicLights.capture(range).finish(range);
        var environment=TerrainBridge.environment();
        var moon=TerrainBridge.moonlight();
        float rain=TerrainBridge.rainAmount();
        var cameraMedia=optics.containingInstances(camera.x(),camera.y(),camera.z());
        if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.opticalScene(terrain.optics(), camera);
        var requested=directPlan(width,height,camera.width,camera.height,environment,moon,rain,
                // Keep the water raster while the native scene lacks the camera's underwater starting medium.
                !cameraMedia.isEmpty() || (!TerrainBridge.requiresCameraWaterMedium() && hasOpticalCandidate(terrain.optics(),camera)),
                diffuseRequested,
                ShadowPresenter.LIGHTING_ENCODING);
        var triangleEmitters=lightsDisabled?List.<OpticalTriangleEmitter>of():scene.opticalTriangleEmitters(atlas);
        OpticalDiagnostics.waterPhotonPath(terrain.optics(),camera,cameraMedia,triangleEmitters);
        // The light grid is independent; exact pixel refinement uses the real raster viewport.
        var projection=ExactProjectionState.builder(camera.width,camera.height)
            .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
            .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
            .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
            .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
        var clock=FrameClock.system();if(previousClock!=null)clock=clock.fromPrevious(previousClock);
        var request=RenderFrameRequest.builder(++sequence,width,height,CameraState.exactProjection(projection))
            .minimumSceneRevision(revision).environment(environment).fog(TerrainBridge.fog())
            .cameraMediumInstanceIds(cameraMedia)
            .opticalTriangleEmitters(triangleEmitters)
            .primitiveBatch(features.primitives()).clock(clock).build();
        var currentResponse=MinecraftLighting.hostResponse();
        var publication=attributes(currentResponse);
        var blockSources=sources.blocks(blocks);
        var dynamicSources=sources.dynamic(dynamic);
        features.shadowMask().sources(blockSources,dynamicSources);
        if (OpticalDiagnostics.ENABLED) {
            String cameraToWorld = Arrays.toString(camera.cameraToWorld());
            String projectionText = Arrays.toString(camera.projection());
            String blockInput = OpticalDiagnostics.inputBytes(blocks.bytes());
            String dynamicInput = OpticalDiagnostics.inputBytes(dynamic.bytes());
            String hostInput = currentResponse == null ? "null" : OpticalDiagnostics.inputFloats(currentResponse.values());
            OpticalDiagnostics.frameInputs(sequence,camera.sequence,cameraToWorld,projectionText,request,
                    "environment="+environment+"|fog="+TerrainBridge.fog()+"|moon="+moon+"|rain="+rain
                            +"|cameraMedia="+cameraMedia+"|sceneRevision="+revision+"|sceneTransactionPending="+changed
                            +"|atlasRevision="+atlasRevision+"|lightRevision="+lightRevision+"|sourceRevision="+OffscreenTerrain.sourceRevision()
                            +"|receiverLightRange="+range+"|opticalRevision="+terrain.optics().revision()
                            +"|opticalSections="+terrain.optics().resident().size()+"|diffuseRequested="+diffuseRequested
                            +"|encoding="+ShadowPresenter.LIGHTING_ENCODING
                            +"|blockLightBytes="+blockInput+"|dynamicLightBytes="+dynamicInput
                            +"|hostResponse="+hostInput.split(",values=",2)[0]
                            +"|opticalTriangleEmitters="+request.opticalTriangleEmitters(),
                    publication,currentResponse,blockSources,dynamicSources,requested);
            OpticalDiagnostics.publicationPayload(sequence,publication);
            OpticalDiagnostics.indirectChain("host-response-payload","sequence",sequence,"generation",attributeGeneration,
                    "identity",currentResponse==null?"null":System.identityHashCode(currentResponse),"values",hostInput);
            OpticalDiagnostics.indirectChain("request",
                    "sequence",sequence,"cameraSequence",camera.sequence,"cameraPosition",camera.x()+","+camera.y()+","+camera.z(),
                    "cameraToWorld",cameraToWorld,"projection",projectionText,
                    "cameraExtent",camera.width+"x"+camera.height,"fieldExtent",width+"x"+height,
                    "plan",requested,"frameRequest",request,"environment",environment,"moon",moon,"rain",rain,
                    "cameraMedia",cameraMedia,"sceneRevision",revision,"sceneTransactionPending",changed,
                    "atlasRevision",atlasRevision,"lightRevision",lightRevision,
                    "blockLightInput",blockInput,"dynamicLightInput",dynamicInput,
                    "blockSources",blockSources,"dynamicSources",dynamicSources,
                    "dynamicLightsMoving",ClientDynamicLights.hasMovingSources(),
                    "sourceRevision",OffscreenTerrain.sourceRevision(),"receiverLightRange",range,
                    "opticalRevision",terrain.optics().revision(),"opticalResidentSections",terrain.optics().resident().size(),
                    "diffuseRequested",diffuseRequested,"encoding",ShadowPresenter.LIGHTING_ENCODING,
                    "hostResponseGeneration",attributeGeneration,
                    "hostResponseIdentity",currentResponse==null?"null":System.identityHashCode(currentResponse),
                    "hostResponseValues",hostInput,"publication",publication,"frameClock",clock,
                    "motionCompatibleWithPrevious",compatibleShadowSky(environment,lastEnvironment)
                            &&compatibleMoon(moon,lastMoon)&&Math.abs(rain-lastRain)<.01f
                            &&motionLightRevision==lightRevision&&motionSourceRevision==OffscreenTerrain.sourceRevision()
                            &&motionAtlasRevision==atlasRevision&&motionSettingsRevision==RenderSettings.revision()
                            &&lastResponse==currentResponse);
        }
        var timing=LightingFrameTiming.start(sequence,prepareStart);
        var future=driver.prepare(request,requested,publication,blockSources,dynamicSources,range,FRAME_TIMEOUT,timing);
        previousClock=clock;pending=new Pending(terrain,camera,future,started,environment,dynamic,
            ClientDynamicLights.hasMovingSources(),OffscreenTerrain.sourceRevision(),lightRevision,atlasRevision,currentResponse,
            moon,rain,RenderSettings.revision(),timing,features.shadowMask());
        presenter.prepareFrame(width,height);
        pendingSources=ClientDynamicLights.currentSources();
        refreshing=reuse;
        if(reuse){reuseTerrain=terrain;reuseCamera=camera;}
    }
    private static boolean hasOpticalCandidate(TerrainFrame.OpticalSections optics,CameraFrame camera){
        var sections=optics.resident();
        if(sections.isEmpty())return false;
        var frustum=new CasterFrustum(camera);
        for(int i=0;i<sections.size();i++){
            var section=sections.get(i);
            if(frustum.mayHitSection(section.x(),section.y(),section.z()))return true;
        }
        return false;
    }
    private NativeLightingPublication attributes(NativeLightingHostResponse currentResponse){
        boolean responseChanged=currentResponse!=response;
        var updates=new ArrayList<NativeLightingPublication.Instance>(scene.attributes());updates.addAll(optics.attributes());
        if(updates.isEmpty()&&!responseChanged)return null;
        response=currentResponse;
        return new NativeLightingPublication(++attributeGeneration,updates,List.of(),null,null,responseChanged?currentResponse:null);
    }
    private ResourceData blockLights(){
        var index=ClientBlockLights.index();
        boolean disabled=!RenderSettings.LOCAL_LIGHTS.enabled();
        if(lightRevision!=index.revision()||lightData.isEmpty()||lightsDisabled!=disabled){
            try(var phase=RenderPhaseEvent.start("block-lights")){
                var packed=(disabled?new BlockLightIndex():index).pack();
                lightData=List.of(new ResourceData(java.nio.ByteBuffer.wrap(packed.bytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)));
                lightRevision=index.revision();lightsDisabled=disabled;
                if(phase!=null){
                    phase.payloadBytes=packed.bytes().length;phase.selectedLights=packed.sources();phase.indexedLights=index.sourceCount();
                }
            }
        }
        return lightData.getFirst();
    }
    @Override public boolean requiresDiffuseMaterial(TerrainFrame terrain) {
        // The material and light coordinates belong to the visible fragment,
        // regardless of whether this dimension has any refracting media.
        return opticalDiffuseRequested(terrain)||(!RenderControl.disabled() && ShadowPresenter.SUPPORTS_OPTICAL_DIFFUSE
                && RenderSettings.SHADOW_SCALE.value()>1 && RenderSettings.SHADOW_RECONSTRUCTION.enabled()
                && RenderSettings.SUN_PENUMBRA.enabled());
    }
    private static boolean opticalDiffuseRequested(TerrainFrame terrain){
        return !RenderControl.disabled() && RenderSettings.OPTICAL_DIFFUSE.enabled()
                && ShadowPresenter.SUPPORTS_OPTICAL_DIFFUSE && !terrain.optics().resident().isEmpty();
    }

    static NativeLightingPlan directPlan(int width,int height,int viewportWidth,int viewportHeight,
            EnvironmentState environment,NativeLightingPlan.Directional moon,float rain,
            boolean cameraMaySeeOptics,boolean requestOpticalDiffuse,NativeLightingPlan.Encoding encoding) {
        var sun=new NativeLightingPlan.Directional(-environment.sunDirectionX(),-environment.sunDirectionY(),-environment.sunDirectionZ(),
                environment.sunIntensity(),1,1,1);
        var style = new NativeLightingStyle(NativeLightingStyle.AdditionMode.HOST_VERTEX_RESPONSE_PARTIAL_SKY_V1,
                0, 0, MinecraftLighting.DAYLIGHT_DIMMING, MinecraftLighting.MOONLIGHT_DIMMING, .8f, .9f, 1, 0, 255, 1);
        var signals=java.util.EnumSet.of(NativeLightingPlan.Signal.DIRECT_GAIN);
        if(REFINE_RELIEF&&ShadowSampling.canRefineDirect(width,height,viewportWidth,viewportHeight)&&BlockAtlas.hasMappedMaterials()){
            signals.add(NativeLightingPlan.Signal.DIRECT_GAIN_REFINEMENT);
            signals.add(NativeLightingPlan.Signal.NORMAL_DISTANCE);
        }
        if(RenderSettings.DIRECTIONAL_SPECULAR.enabled())signals.add(NativeLightingPlan.Signal.DIRECTIONAL_SPECULAR);
        if(RenderSettings.SHADOW_RECONSTRUCTION.enabled()&&RenderSettings.SUN_PENUMBRA.enabled())
            signals.add(NativeLightingPlan.Signal.DIRECT_SHADOW_CONTOURS);
        if(cameraMaySeeOptics&&RenderSettings.DIELECTRIC_RADIANCE.enabled()){
            signals.add(NativeLightingPlan.Signal.DIELECTRIC_RADIANCE);
            if(RenderSettings.DIELECTRIC_REFINEMENT.enabled()
                    && ShadowSampling.canRefineDielectric(width,height,viewportWidth,viewportHeight))
                signals.add(NativeLightingPlan.Signal.DIELECTRIC_REFINEMENT);
        }
        // A medium outside the camera frustum can still refract light onto a visible receiver.
        if(requestOpticalDiffuse&&encoding==NativeLightingPlan.Encoding.HDR_FLOAT16){
            signals.add(NativeLightingPlan.Signal.INDIRECT_DIFFUSE);
            signals.add(NativeLightingPlan.Signal.NORMAL_DISTANCE);
        }
        // Request optical diffuse only; zero GI samples leaves ordinary one-bounce lighting disabled.
        var plan = new NativeLightingPlan(width,height,signals,0,6,0,style,sun,moon)
                .withEncoding(encoding)
                .withDirectAlphaMode(SPARSE_DIRECT_VISIBILITY
                        ? NativeLightingPlan.DirectAlphaMode.RECONSTRUCTION_COVERAGE_WITH_SPARSE_VISIBILITY
                        : NativeLightingPlan.DirectAlphaMode.RECONSTRUCTION_COVERAGE_V1)
                .withSurfaceWetness(rain)
                .withWetFilmRoughnessResponse(.55f,.72f,1.15f)
                .withSunAngularRadius(MinecraftLighting.sunAngularRadius(rain));
        return signals.contains(NativeLightingPlan.Signal.INDIRECT_DIFFUSE)
                ? plan.withDiffuseOutput(NativeLightingPlan.DiffuseOutput.MATERIAL_INDEPENDENT) : plan;
    }

    private static boolean compatibleShadowSky(EnvironmentState a,EnvironmentState b){
        if(b==null)return false;
        double x=a.sunDirectionX()-b.sunDirectionX(),y=a.sunDirectionY()-b.sunDirectionY(),z=a.sunDirectionZ()-b.sunDirectionZ();
        return x*x+y*y+z*z<1e-6&&Math.abs(a.sunIntensity()-b.sunIntensity())<.01;
    }
    private static boolean compatibleMoon(NativeLightingPlan.Directional a,NativeLightingPlan.Directional b){
        if(a==null||b==null)return a==b;
        float x=a.x()-b.x(),y=a.y()-b.y(),z=a.z()-b.z();
        return x*x+y*y+z*z<1e-6f&&Math.abs(a.weight()-b.weight())<.01f;
    }
    private boolean deliver(CameraFrame camera){
        var value=pending;pending=null;
        refreshing=false;
        try {
            boolean compatible=compatibleShadowSky(value.environment(),lastEnvironment)
                &&compatibleMoon(value.moon(),lastMoon)&&Math.abs(value.rain()-lastRain)<.01f
                &&motionLightRevision==value.lightRevision()&&motionSourceRevision==value.sourceRevision()
                &&motionAtlasRevision==value.atlasRevision()&&motionSettingsRevision==value.settingsRevision()
                // History stores geometry, not last frame's colour. Vanilla torch
                // flicker republishes the LUT even when the shadow has not moved.
                &&nearResponse(value.response(),lastResponse)
                &&lastDynamic!=null&&(value.dynamic()==lastDynamic||(!value.movingSources()&&!motionHadSources));
            if(motionAtlasRevision!=value.atlasRevision())presenter.invalidateVisibility();
            presenter.frameCamera(camera,compatible);
            presenter.featureShadows(value.shadowMask(),value.movingSources());
            long deliveryStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            var packet=driver.takeOutput(value.future());
            var timing=value.timing();
            long presentStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            if(timing!=null)timing.compositeStart=presentStarted;
            boolean presented;
            try(var lease=packet.lease()){
                acceptNativePacket(packet.request());
                presented=presenter.present(lease);
            }
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("shared.traceComposite",presentStarted);
            if(timing!=null){
                timing.compositeEnd=System.nanoTime();
                timing.presented=presented;
                if(driver.needsDisplayCommit())displayTiming=timing;else timing.commit();
            }
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("shared.traceDelivery",deliveryStarted);
            if(!presented){RenderStatus.waiting("等待窗口颜色附件就绪");return false;}
            deliveredFrames++;tracedFrames++;
            lastEnvironment=value.environment();lastDynamic=value.dynamic();lastResponse=value.response();
            lastMoon=value.moon();lastRain=value.rain();
            motionLightRevision=value.lightRevision();motionSourceRevision=value.sourceRevision();
            motionAtlasRevision=value.atlasRevision();motionSettingsRevision=value.settingsRevision();motionHadSources=value.movingSources();
            litTerrain=value.terrain();litCamera=camera;litAt=System.nanoTime();relights=0;
            litSources=pendingSources;
            RenderStatus.active(scene.size(),(System.nanoTime()-value.started())/1e6);
            if(!hasPresented){MCVulkanRTClient.LOG.info("RESIDENT_RTXPT_SCENE: nativeLifecycle=true, cameraSelectionChurn=false, sections={}, extent={}x{}",scene.size(),shadowWidth,shadowHeight);hasPresented=true;}
            return true;
        }finally{retirePending();}
    }
    private void retirePending(){
        if(driver==null)return;
        var retired=driver.retire();
        if(retired!=null)acceptNativePacket(retired.request());
    }
    @Override public void commitDisplay(){
        if(driver==null||!driver.needsDisplayCommit())return;
        var timing=displayTiming;displayTiming=null;
        long start=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        if(timing!=null)timing.displayWaitStart=start;
        try{driver.commitDisplay(Math.min(FRAME_TIMEOUT.toNanos(),MAX_PRESENTATION_WAIT_NANOS));}
        catch(RuntimeException|Error failure){if(timing!=null)timing.presented=false;throw failure;}
        finally{
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("shared.displayCommitWait",start);
            if(timing!=null){timing.displayWaitEnd=System.nanoTime();timing.commit();}
        }
    }
    private void acceptNativePacket(RenderFrameRequest request){
        revision=request.minimumSceneRevision();features.submitted(request.primitiveBatch());
    }
    @Override public void resetWorld(){if(worldResourcesUsed)close();}
    @Override public void close(){
        Throwable failure=null;
        pending=null;
        refreshing=false;litSources=pendingSources=List.of();
        litTerrain=reuseTerrain=null;litCamera=reuseCamera=null;
        failure=cleanup(failure,presenter::close);
        if(driver!=null)failure=cleanup(failure,()->{
            nativeRetirement=driver.closeAsync();
            driver=null;
        });
        failure=cleanup(failure,atlas::close);failure=cleanup(failure,features::close);
        scene.reset();optics.reset();sources.reset();
        revision=sequence=attributeGeneration=0;atlasRevision=lightRevision=-1;lightData=List.of();response=null;previousClock=null;
        lastEnvironment=null;lastDynamic=null;lastResponse=null;
        worldResourcesUsed=false;
        lastMoon=null;lastRain=0;
        motionLightRevision=motionSourceRevision=motionAtlasRevision=Long.MIN_VALUE;motionHadSources=false;lightsDisabled=false;hasPresented=false;
        if(failure instanceof RuntimeException e)throw e;
        if(failure instanceof Error e)throw e;
    }
    private static Throwable cleanup(Throwable failure,Runnable release){
        try{release.run();}catch(RuntimeException|Error e){if(failure==null)return e;failure.addSuppressed(e);}
        return failure;
    }
}
