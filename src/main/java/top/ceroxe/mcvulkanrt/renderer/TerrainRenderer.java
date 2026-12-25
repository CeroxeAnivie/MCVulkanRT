package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.Future;
import top.ceroxe.mcvulkanrt.*;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.lighting.*;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.RtxptRenderers;
import top.ceroxe.rt.renderer.rtxpt.VisibleSurfaceShadowTarget;

/** Persistent chunk scene and current-frame RT lighting; MC retains exact color and depth. */
public final class TerrainRenderer implements TerrainBridge.Sink {
    private static final boolean REFINE_RELIEF = !Boolean.getBoolean("mcvulkanrt.disableReliefRefinement");
    // Startup remains nonblocking while native pipelines are created. After startup,
    // retain the exact world/RT pair instead of alternating with unlit world frames.
    private static final long MAX_PRESENTATION_WAIT_NANOS=Duration.ofSeconds(2).toNanos();
    private final java.nio.file.Path runtimeCacheRoot;
    public TerrainRenderer() {
        this(RuntimeCache.root(System.getProperties(), net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath()));
    }
    TerrainRenderer(java.nio.file.Path runtimeCacheRoot) { this.runtimeCacheRoot = Objects.requireNonNull(runtimeCacheRoot); }
    private static volatile long deliveredFrames,tracedFrames;
    private static volatile int shadowWidth,shadowHeight;
    public static long deliveredFrames(){return deliveredFrames;}
    public static long tracedFrames(){return tracedFrames;}
    // Retain the benchmark counter contract. Every delivery consumes a fresh packet.
    public static long reusedFrames(){return 0;}
    public static int shadowWidth(){return shadowWidth;}
    public static int shadowHeight(){return shadowHeight;}
    private final AtlasReader atlas=new AtlasReader();
    @Override public void atlasesReady() {
        atlas.prepareAtlases(net.minecraft.client.Minecraft.getInstance());
    }
    private final FeatureScene features=new FeatureScene();
    private final ShadowPresenter presenter=new ShadowPresenter();
    private final VisibleSurfaceHints surfaceHints=new VisibleSurfaceHints();
    private SurfaceReservation surfaceReservation;
    private record SurfaceReservation(TerrainFrame terrain,CameraFrame camera,
            java.util.concurrent.CompletableFuture<Optional<VisibleSurfaceShadowTarget>> result) { }
    private long surfaceGeneration;
    private int surfaceWidth,surfaceHeight,surfaceGridWidth,surfaceGridHeight;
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
    private boolean hasPresented,lightsDisabled;
    private record Pending(TerrainFrame terrain,CameraFrame camera,
        Future<NativeLightingDriver.Packet> future,long started,LightingValidity inputs,LightingFrameTiming timing,TerrainWind.Frame rasterWind) {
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
        if(surfaceReservation!=null&&surfaceReservation.terrain()==terrain&&surfaceReservation.camera()==camera)return;
        abandonSurfaceReservation();
        // The previous native submission is joined at the actual swap boundary by
        // TerrainBridge.allowDisplay(). Don't block the next frame's early preparation;
        // its scene/UI work can overlap the tail of that submission.
        if(RenderControl.disabled())return;
        if(Boolean.getBoolean("mcvulkanrt.disableEarlyRtSubmit"))return;
        // A repeated prepare for the same envelope cannot submit another packet.
        // The actual consumption boundary still verifies every input.
        if(pending!=null&&pending.belongsTo(terrain,camera))return;
        if(!readyForFrame(terrain,camera,0)||pending!=null)return;
        if(hasPresented&&driver!=null&&surfaceHints.supported()&&!TerrainBridge.requiresCameraWaterMedium()){
            int divisor=RenderSettings.SHADOW_SCALE.value();
            boolean aligned=divisor>1&&ShadowSampling.pixelAlignedTransmission(terrain.optics(),opticalDiffuseRequested(terrain));
            int w=ShadowSampling.extent(camera.width,divisor,aligned),h=ShadowSampling.extent(camera.height,divisor,aligned);
            setSurfaceExtent(camera,w,h);
            if(w!=camera.width||h!=camera.height){
                var result=driver.reserveVisibleSurface(sequence+1,surfaceGeneration,camera.width,camera.height,w,h);
                surfaceReservation=new SurfaceReservation(terrain,camera,result);
                // Raster commands haven't run yet. Do not submit a frame using a
                // previous receiver attachment; this opt-in waits until after opaque.
                return;
            }
        }
        prepareFrame(terrain,camera);
    }
    @Override public boolean capturesVisibleSurface(){return surfaceReservation!=null;}
    private void setSurfaceExtent(CameraFrame camera,int w,int h){
        if(camera.width==surfaceWidth&&camera.height==surfaceHeight&&w==surfaceGridWidth&&h==surfaceGridHeight)return;
        surfaceWidth=camera.width;surfaceHeight=camera.height;surfaceGridWidth=w;surfaceGridHeight=h;
        surfaceHints.resetViewport(++surfaceGeneration);
    }
    private void abandonSurfaceReservation(){
        var old=surfaceReservation;surfaceReservation=null;
        if(old!=null&&driver!=null)driver.abandonVisibleSurface(old.result(),false);
    }
    private VisibleSurfaceShadowTarget produceVisibleSurface(TerrainFrame terrain,CameraFrame camera,int width,int height){
        var choice=surfaceReservation;surfaceReservation=null;
        if(VisibleSurfaceHints.ENABLED)setSurfaceExtent(camera,width,height);
        if(choice==null)return null;
        if(choice.terrain()!=terrain||choice.camera()!=camera||!choice.result().isDone()){
            driver.abandonVisibleSurface(choice.result(),false);return null;
        }
        VisibleSurfaceShadowTarget target=null;
        try{
            target=choice.result().join().orElse(null);
            if(target==null)return null;
            if(target.viewportGeneration()==surfaceGeneration&&target.gridWidth()==width&&target.gridHeight()==height&&target.frameSequence()==sequence
                    &&surfaceHints.produce(target,camera))return target;
            driver.abandonVisibleSurface(choice.result(),false);
        }catch(RuntimeException|LinkageError failure){
            // A failing GL context may already own the resource. Never wait
            // for a signal which may not exist or put the slot back into rotation.
            if(target!=null)driver.quarantineVisibleSurface(target);
            surfaceHints.disable(failure);
        }
        return null;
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
            abandonSurfaceReservation();
            if(pending!=null&&pending.future().isDone()){
                var stale=pending;pending=null;
                driver.discardCompleted(stale.future());
            }
            RenderStatus.disabled();
            return false;
        }
        long deadline=hasPresented?System.nanoTime()+Math.min(FRAME_TIMEOUT.toNanos(),MAX_PRESENTATION_WAIT_NANOS):0;
        if(!readyForFrame(terrain,camera,deadline)){if(!hasPresented)driver.reportStartup();return false;}
        if (pending == null) prepareFrame(terrain, camera);
        abandonSurfaceReservation();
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
        // Even a matching envelope can be invalidated between early submit and display.
        if(pending!=null){
            boolean same=pending.belongsTo(terrain,camera);
            boolean raster=same||(!hasPresented&&sameStartupRaster(pending.terrain(),pending.camera(),terrain,camera));
            if(raster&&pending.rasterWind().equals(TerrainDiffuseReceiver.nativeWindFrame())
                    &&inputMismatch(pending.inputs(),terrain,camera,same)==null)return true;
            // Retire an abandoned render before submitting another, without
            // ever importing its lighting against a different camera/depth pair.
            if(!awaitPresentation(pending.future(),deadline,"previous lighting packet"))return false;
            var stale=pending;pending=null;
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
    private String inputMismatch(LightingValidity inputs,TerrainFrame terrain,CameraFrame camera,
            boolean sameSubmission){
        String miss=inputs.mismatch(RenderSettings.revision(),OffscreenTerrain.sourceRevision(),atlas.generation(),
                ClientBlockLights.index().revision(),TerrainBridge.environment(),TerrainBridge.moonlight(),TerrainBridge.rainAmount(),
                TerrainBridge.fog(),TerrainBridge.requiresCameraWaterMedium(),MinecraftLighting.hostResponse());
        if(miss!=null)return miss;
        var capture=FeatureGeometry.snapshot();
        // A failed capture has no caster evidence for reuse, but its own current
        // submission still has the intentional incomplete-capture fallback.
        if(!(sameSubmission&&!capture.complete()&&features.sameCapture(capture)&&!inputs.casters().complete())
                &&!features.stillSelected(inputs.casters(),capture,camera,atlas,terrain))return "casters";
        if(!atlas.stillPublished(inputs.atlasContent()))return "materials";
        var range=features.lightRange(scene.lightRange());
        var verifiedLights=sources.dynamic(ClientDynamicLights.capture(range).finish(range));
        return LightingValidity.sameLights(inputs.dynamic(),verifiedLights)?null:"dynamic";
    }
    private void prepareFrame(TerrainFrame terrain,CameraFrame camera){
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
        boolean diffuseRequested=opticalDiffuseRequested(terrain);
        int divisor=RenderSettings.SHADOW_SCALE.value();
        boolean pixelAligned=divisor>1 && ShadowSampling.pixelAlignedTransmission(terrain.optics(),diffuseRequested);
        int width=ShadowSampling.extent(camera.width,divisor,pixelAligned);
        int height=ShadowSampling.extent(camera.height,divisor,pixelAligned);
        if(!features.poll(FeatureGeometry.snapshot(),camera,atlas,terrain))
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("entity.incompleteCapture",1);
        if(!atlas.poll(terrain,features.atlasParts())){RenderStatus.waiting("等待镂空纹理");return;}
        if(MinecraftLighting.hostResponse()==null){RenderStatus.waiting("等待原生光照表");return;}
        long started=System.nanoTime();
        shadowWidth=width;shadowHeight=height;
        var transaction=SceneTransaction.builder(revision+1);
        boolean reset=atlasRevision!=atlas.generation();
        if(reset){transaction.resetScene();scene.reset();features.resetAssets();response=null;
            transaction.upsert(MaterialAsset.builder(1).doubleSided(false).roughness(SurfaceRoughness.UNSPECIFIED).build());
            transaction.upsert(MaterialAsset.builder(TerrainSurfaceFlags.EMISSIVE_MATERIAL).baseColorRgba8(0xff000000)
                .emissive(new Rgb(1,1,1)).doubleSided(false).build());}
        boolean changed=reset|atlas.publish(transaction);
        var wind=TerrainDiffuseReceiver.nativeWindFrame();
        changed|=scene.synchronize(terrain,atlas,transaction,wind);changed|=features.synchronize(transaction);
        changed|=optics.synchronize(terrain.optics(),transaction,reset);
        if(changed){var mutation=transaction.build();driver.apply(mutation);revision=mutation.revision();}
        atlas.accepted();atlasRevision=atlas.generation();
        var blocks=blockLights();var range=features.lightRange(scene.lightRange());
        var dynamic=ClientDynamicLights.capture(range).finish(range);
        var environment=TerrainBridge.environment();
        var moon=TerrainBridge.moonlight();
        var fog=TerrainBridge.fog();
        boolean cameraWater=TerrainBridge.requiresCameraWaterMedium();
        float rain=TerrainBridge.rainAmount();
        var cameraMedia=optics.containingInstances(camera.x(),camera.y(),camera.z());
        if (OpticalDiagnostics.ENABLED) OpticalDiagnostics.opticalScene(terrain.optics(), camera);
        var requested=directPlan(width,height,camera.width,camera.height,environment,moon,rain,
                // Keep the water raster while the native scene lacks the camera's underwater starting medium.
                !cameraMedia.isEmpty() || (!cameraWater && hasOpticalCandidate(terrain.optics(),camera)),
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
            .minimumSceneRevision(revision).environment(environment).fog(fog)
            .cameraMediumInstanceIds(cameraMedia)
            .opticalTriangleEmitters(triangleEmitters)
            .primitiveBatch(features.primitives()).clock(clock).build();
        var currentResponse=MinecraftLighting.hostResponse();
        var publication=attributes(currentResponse);
        var blockSources=sources.blocks(blocks);
        var dynamicSources=sources.dynamic(dynamic);
        var inputs=new LightingValidity(RenderSettings.revision(),OffscreenTerrain.sourceRevision(),atlasRevision,
                atlas.contentRevision(),lightRevision,environment,moon,rain,fog,cameraWater,currentResponse,dynamicSources,features.selection());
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
                    "hostResponseValues",hostInput,"publication",publication,"frameClock",clock);
        }
        var timing=LightingFrameTiming.start(sequence,prepareStart);
        var visible=produceVisibleSurface(terrain,camera,width,height);
        Future<NativeLightingDriver.Packet> future;
        try{future=driver.prepare(request,requested,publication,blockSources,dynamicSources,range,FRAME_TIMEOUT,timing,visible);}
        catch(RuntimeException|Error failure){
            if(visible!=null)driver.abandonVisibleSurface(java.util.concurrent.CompletableFuture.completedFuture(Optional.of(visible)),true);
            throw failure;
        }
        previousClock=clock;pending=new Pending(terrain,camera,future,started,inputs,timing,wind);
        presenter.prepareFrame(width,height);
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
    @Override public boolean alignedLightingGrid(int width,int height){
        return worldResourcesUsed&&width==shadowWidth&&height==shadowHeight;
    }
    @Override public boolean requiresDiffuseMaterial(TerrainFrame terrain) {
        // The material and light coordinates belong to the visible fragment,
        // regardless of whether this dimension has any refracting media.
        return !RenderControl.disabled() && ShadowPresenter.SUPPORTS_RECEIVER;
    }
    private static boolean opticalDiffuseRequested(TerrainFrame terrain){
        return !RenderControl.disabled() && RenderSettings.OPTICAL_DIFFUSE.enabled()
                && ShadowPresenter.SUPPORTS_OPTICAL_DIFFUSE && !terrain.optics().resident().isEmpty();
    }

    // Do not switch on an extra light transport budget for existing players.
    // The optional finite bounce uses the same irradiance plane as transmission.
    private static final int BOUNCE_SAMPLES=Integer.getInteger("mcvulkanrt.nativeBounceSamples",0);
    public static boolean nativeBounceEnabled(){return BOUNCE_SAMPLES>0;}
    static NativeLightingPlan directPlan(int width,int height,int viewportWidth,int viewportHeight,
            EnvironmentState environment,NativeLightingPlan.Directional moon,float rain,
            boolean cameraMaySeeOptics,boolean requestOpticalDiffuse,NativeLightingPlan.Encoding encoding) {
        return directPlan(width,height,viewportWidth,viewportHeight,environment,moon,rain,
                cameraMaySeeOptics,requestOpticalDiffuse,encoding,BOUNCE_SAMPLES);
    }
    static NativeLightingPlan directPlan(int width,int height,int viewportWidth,int viewportHeight,
            EnvironmentState environment,NativeLightingPlan.Directional moon,float rain,
            boolean cameraMaySeeOptics,boolean requestOpticalDiffuse,NativeLightingPlan.Encoding encoding,int samples) {
        if(samples<0||samples>8)throw new IllegalArgumentException("nativeBounceSamples must be between 0 and 8");
        if(samples>0&&(!ShadowPresenter.SUPPORTS_RECEIVER||encoding!=NativeLightingPlan.Encoding.HDR_FLOAT16))
            throw new IllegalArgumentException("Native bounce requires HDR lighting and receiver evidence");
        var sun=new NativeLightingPlan.Directional(-environment.sunDirectionX(),-environment.sunDirectionY(),-environment.sunDirectionZ(),
                environment.sunIntensity(),1,1,1);
        var style = new NativeLightingStyle(NativeLightingStyle.AdditionMode.HOST_VERTEX_RESPONSE_PARTIAL_SKY_V1,
                0, 0, MinecraftLighting.DAYLIGHT_DIMMING, MinecraftLighting.MOONLIGHT_DIMMING, .8f, .9f, 1, 0, 255, 1);
        var signals=java.util.EnumSet.of(NativeLightingPlan.Signal.DIRECT_GAIN);
        // Receiver ownership is independent of refractive media and of GI.
        boolean coarse=width!=viewportWidth || height!=viewportHeight;
        if(ShadowPresenter.SUPPORTS_RECEIVER){
            signals.add(NativeLightingPlan.Signal.NORMAL_DISTANCE);
            if(coarse)signals.add(NativeLightingPlan.Signal.RECEIVER_IDENTITY);
        }
        if(samples==0&&ShadowPresenter.SUPPORTS_RECEIVER&&REFINE_RELIEF&&ShadowSampling.canRefineDirect(width,height,viewportWidth,viewportHeight)&&BlockAtlas.hasMappedMaterials()){
            signals.add(NativeLightingPlan.Signal.DIRECT_GAIN_REFINEMENT);
            signals.add(NativeLightingPlan.Signal.NORMAL_DISTANCE);
        }
        if(RenderSettings.DIRECTIONAL_SPECULAR.enabled())signals.add(NativeLightingPlan.Signal.DIRECTIONAL_SPECULAR);
        if(coarse&&ShadowPresenter.SUPPORTS_RECEIVER&&RenderSettings.SHADOW_RECONSTRUCTION.enabled()&&RenderSettings.SUN_PENUMBRA.enabled())
            signals.add(NativeLightingPlan.Signal.DIRECT_SHADOW_CONTOURS);
        if(cameraMaySeeOptics&&RenderSettings.DIELECTRIC_RADIANCE.enabled()){
            signals.add(NativeLightingPlan.Signal.DIELECTRIC_RADIANCE);
            if(RenderSettings.DIELECTRIC_REFINEMENT.enabled()
                    && ShadowSampling.canRefineDielectric(width,height,viewportWidth,viewportHeight))
                signals.add(NativeLightingPlan.Signal.DIELECTRIC_REFINEMENT);
        }
        // A medium outside the camera frustum can still refract light onto a visible receiver.
        if((requestOpticalDiffuse||samples>0)&&ShadowPresenter.SUPPORTS_RECEIVER&&encoding==NativeLightingPlan.Encoding.HDR_FLOAT16){
            signals.add(NativeLightingPlan.Signal.INDIRECT_DIFFUSE);
            signals.add(NativeLightingPlan.Signal.NORMAL_DISTANCE);
        }
        var plan = new NativeLightingPlan(width,height,signals,samples,6,samples==0?0:.35f,style,sun,moon)
                .withEncoding(encoding)
                .withDirectAlphaMode(NativeLightingPlan.DirectAlphaMode.RECONSTRUCTION_COVERAGE_V1)
                .withSurfaceWetness(rain)
                .withWetFilmRoughnessResponse(.55f,.72f,1.15f)
                .withSunAngularRadius(MinecraftLighting.sunAngularRadius(rain));
        return signals.contains(NativeLightingPlan.Signal.INDIRECT_DIFFUSE)
                ? plan.withDiffuseOutput(NativeLightingPlan.DiffuseOutput.MATERIAL_INDEPENDENT) : plan;
    }

    private LightingFrameLease returningLease;
    private void returnLease(){
        if(returningLease==null)return;
        returningLease.close();
        returningLease=null;
    }
    private boolean deliver(CameraFrame camera){
        var value=pending;pending=null;
        try {
            presenter.frameCamera(camera);
            long deliveryStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            returnLease();
            var packet=driver.takeOutput(value.future());
            returningLease=packet.lease();
            var timing=value.timing();
            long presentStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            if(timing!=null)timing.compositeStart=presentStarted;
            boolean presented;
            try{
                if(!packet.request().camera().hasExactProjection())
                    throw new IllegalStateException("Terrain lighting requires an exact raster projection");
                acceptNativePacket(packet.request());
                presented=presenter.present(returningLease);
            }catch(RuntimeException|Error failure){
                try{returnLease();}catch(RuntimeException|Error cleanup){if(cleanup!=failure)failure.addSuppressed(cleanup);}
                throw failure;
            }
            // present() owns the lease through its close, including early returns.
            returningLease=null;
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("shared.traceComposite",presentStarted);
            if(timing!=null){
                timing.compositeEnd=System.nanoTime();
                timing.presented=presented;
                if(driver.needsDisplayCommit())displayTiming=timing;else timing.commit();
            }
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("shared.traceDelivery",deliveryStarted);
            if(!presented){RenderStatus.waiting("等待窗口颜色附件就绪");return false;}
            deliveredFrames++;tracedFrames++;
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
        abandonSurfaceReservation();surfaceHints.close();
        // Imported textures and pending GL completions borrow native handles.
        // A failed drain must leave the native owner available for a retry.
        presenter.close();
        returnLease();
        if(driver!=null){
            var retiring=driver;
            nativeRetirement=retiring.closeAsync().exceptionallyCompose(closeFailure->{
                MCVulkanRTClient.LOG.warn("Native lighting retirement failed; retrying on its owner",closeFailure);
                return retiring.closeAsync();
            }).whenComplete((ignored,error)->{
                if(error!=null)MCVulkanRTClient.LOG.error("Cannot reopen native lighting after failed retirement",error);
            });
            driver=null;
        }
        failure=cleanup(failure,atlas::close);failure=cleanup(failure,features::close);
        scene.reset();optics.reset();sources.reset();
        revision=sequence=attributeGeneration=0;atlasRevision=lightRevision=-1;lightData=List.of();response=null;previousClock=null;
        worldResourcesUsed=false;shadowWidth=shadowHeight=0;
        lightsDisabled=false;hasPresented=false;
        if(failure instanceof RuntimeException e)throw e;
        if(failure instanceof Error e)throw e;
    }
    private static Throwable cleanup(Throwable failure,Runnable release){
        try{release.run();}catch(RuntimeException|Error e){if(failure==null)return e;failure.addSuppressed(e);}
        return failure;
    }
}
