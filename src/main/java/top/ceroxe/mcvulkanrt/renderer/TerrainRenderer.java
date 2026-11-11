package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import java.util.Map;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.RenderPhaseEvent;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.rt.renderer.rtxpt.RtxptRenderers;

/** Persistent terrain instances; synchronous delivery keeps camera and native depth coherent. */
public final class TerrainRenderer implements TerrainBridge.Sink {
    private static volatile long deliveredFrames;
    private static volatile long tracedFrames, reusedFrames;
    private static volatile int shadowWidth, shadowHeight;
    public static long deliveredFrames() { return deliveredFrames; }
    public static long tracedFrames() { return tracedFrames; }
    public static long reusedFrames() { return reusedFrames; }
    public static int shadowWidth() { return shadowWidth; }
    public static int shadowHeight() { return shadowHeight; }
    private final AtlasReader atlas = new AtlasReader();
    private final FeatureScene features=new FeatureScene();
    private final ShadowPresenter presenter = new ShadowPresenter();
    private final Long2ObjectLinkedOpenHashMap<ResidentMesh> resident = new Long2ObjectLinkedOpenHashMap<>(1024);
    private final Map<MeshLocation, ResidentMesh> locations = new java.util.HashMap<>();
    private final LongOpenHashSet wanted = new LongOpenHashSet();
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<ResidentMesh> activations =
            new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private final long inactiveInstanceBytes = Math.clamp(Long.getLong("mcvulkanrt.offscreenCacheMiB", 16L), 0L, 128L) * 1024 * 1024;
    private final SurfaceVisibility surfaces = new SurfaceVisibility();
    private final SceneChurnAudit<MeshLocation,TerrainMesh> churn=
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.ENABLED&&Boolean.getBoolean("mcvulkanrt.sceneChurnAudit")
            ?new SceneChurnAudit<>(Math.clamp(Integer.getInteger("mcvulkanrt.sceneChurnHistory",16384),1024,131072),
                top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming::count):null;
    private java.util.List<ResourceData> frameData = java.util.List.of();
    private final TerrainCacheBudget cacheBudget = new TerrainCacheBudget(Long.getLong("mcvulkanrt.offscreenCacheMiB"));
    private final TerrainSelectionReuse terrainReuse = new TerrainSelectionReuse();
    private long selectedTerrainBytes, lastTerrainSeen;
    private long checkedSourceRevision=Long.MIN_VALUE;
    private static final long CACHE_GRACE_NS = 3_000_000_000L;
    private NativeLightingDriver driver;
    private final NativeLightSources nativeSources=new NativeLightSources();
    private final Map<Long,NativeLightingPublication.Instance> nativeInstances=new java.util.HashMap<>();
    private long nativeGeneration,nativeSceneRevision=-1,terrainAttributeRevision;
    private ResourceData nativeSurfaceData;
    private NativeLightingHostResponse nativeResponse;
    private long revision, sequence, atlasRevision = -1;
    private FrameClock previousTraceClock;
    private long lightRevision = -1;
    private java.util.List<ResourceData> lightData = java.util.List.of();
    private BlockLightIndex.SectionRange receiverLightRange;
    private boolean lightsDisabled;
    private boolean reported;
    private CameraFrame lastCamera;
    private long motionLightRevision=Long.MIN_VALUE,motionSourceRevision=Long.MIN_VALUE;
    private boolean motionHadSources;
    private static boolean compatibleShadowSky(EnvironmentState a,EnvironmentState b) {
        if(b==null)return false;
        double x=a.sunDirectionX()-b.sunDirectionX(),y=a.sunDirectionY()-b.sunDirectionY(),z=a.sunDirectionZ()-b.sunDirectionZ();
        return x*x+y*y+z*z<1e-6 && Math.abs(a.sunIntensity()-b.sunIntensity())<.01;
    }
    private long lastRevision = -1;
    private EnvironmentState lastEnvironment;
    private DistanceFogState lastFog;
    private java.util.List<ResourceData> lastLights;
    private FramePrimitiveBatch lastPrimitives;
    private static final boolean AUDIT_REUSE=Boolean.getBoolean("mcvulkanrt.cacheAudit");
    private PendingRender pendingRender;
    private record PendingRender(TerrainFrame terrain,CameraFrame camera,int width,int height,
            EnvironmentState environment,DistanceFogState fog,java.util.List<ResourceData> lights,
            RenderFrameRequest request,java.util.concurrent.Future<NativeLightingDriver.Packet> gpu,long preparationNanos) {}
    private long auditSameCamera,auditScene,auditStatic,auditSurface,auditDynamic,auditNative;
    private final Duration timeout = Duration.ofMillis(Math.clamp(Long.getLong("mcvulkanrt.timeoutMs", 2000L), 50L, 30_000L));

    public static RendererConfig configuration() {
        return RtxptRenderers.nativeLightingConfiguration().copyBuilder()
                .resources(RendererResourceOptions.medium().withAssetBytes(1024L<<20,256L<<20,1280L<<20)).build();
    }


    @Override public void prepare(TerrainFrame terrain,CameraFrame camera){
        if(Boolean.getBoolean("mcvulkanrt.disableEarlyRtSubmit"))return;
        cancelPending();prepareOrRender(terrain,camera,true);
    }
    @Override public void render(TerrainFrame terrain, CameraFrame camera) {
        var pending=pendingRender;pendingRender=null;
        if(pending!=null&&pending.terrain()==terrain&&pending.camera()==camera){deliver(pending);return;}
        if(pending!=null&&pending.gpu()!=null)retirePending();
        prepareOrRender(terrain,camera,false);
    }
    private void prepareOrRender(TerrainFrame terrain,CameraFrame camera,boolean prepareOnly) {
        presenter.retire();
        if (Boolean.getBoolean("mcvulkanrt.disabled")) { RenderStatus.disabled(); return; }
        if (terrain.sections().isEmpty()) { RenderStatus.waiting("等待地形网格"); return; }
        var featureFrame=FeatureGeometry.snapshot();
        if(!featureFrame.complete()){RenderStatus.waiting("等待实体阴影几何");return;}
        if(!features.poll(featureFrame,camera,atlas)){RenderStatus.waiting("等待实体阴影几何");return;}
        if(!atlas.poll(terrain,features.atlasParts())){RenderStatus.waiting("等待镂空纹理");return;}
        long started = System.nanoTime();
        if (MinecraftLighting.hostResponse()==null) { RenderStatus.waiting("等待原生光照表"); return; }
        if (driver == null) {
            presenter.enableGpu();driver=new NativeLightingDriver();
            MCVulkanRTClient.LOG.info("RTRendererAPI 8.0.0: RTXPT independent direct lighting, GPU external image");
        }
        int width = ShadowSampling.extent(camera.width), height = ShadowSampling.extent(camera.height);
        shadowWidth = width; shadowHeight = height;
        presenter.prepareFrame(width, height);
        try (var phase = new RenderPhaseEvent("scene-sync")) { synchronize(terrain, phase); }
        var environment = TerrainBridge.environment();
        var fog = TerrainBridge.fog();
        var lights = lights();
        var dynamic = top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.capture(receiverLightRange).finish(receiverLightRange);
        var surfaceData = surfaces.finish();
        var nativeLight=MinecraftLighting.response();
        if (frameData.isEmpty() || frameData.get(0) != lights.getFirst() || frameData.get(1) != surfaceData || frameData.get(2) != dynamic || frameData.get(3)!=nativeLight) {
            frameData = java.util.List.of(lights.getFirst(), surfaceData, dynamic,nativeLight);
        }
        // Exact inputs only. Native color/depth still render every frame; no stale camera or light approximation.
        boolean sameCamera=camera.sameView(lastCamera);
        if(AUDIT_REUSE&&top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.ENABLED){
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count(prepareOnly?"reuse.prepareChecks":"reuse.renderChecks",1);
            if(sameCamera&&lastLights!=null){
                top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("reuse.sameCamera",1);
                if(revision!=lastRevision)top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("reuse.reject.scene",1);
                if(!environment.equals(lastEnvironment))top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("reuse.reject.environment",1);
                if(!fog.equals(lastFog))top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("reuse.reject.fog",1);
                if(frameData.get(0)!=lastLights.get(0))top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("reuse.reject.blockLights",1);
                if(frameData.get(1)!=lastLights.get(1))top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("reuse.reject.surfaces",1);
                if(frameData.get(2)!=lastLights.get(2))top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("reuse.reject.dynamicLights",1);
                if(frameData.get(3)!=lastLights.get(3))top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("reuse.reject.nativeResponse",1);
                if(features.primitives()!=lastPrimitives)top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("reuse.reject.primitives",1);
                if(revision==lastRevision&&environment.equals(lastEnvironment)&&fog.equals(lastFog)
                        &&frameData==lastLights&&features.primitives()==lastPrimitives)
                    top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("reuse.exactInputs",1);
            }
        }
        if(AUDIT_REUSE&&sameCamera&&lastLights!=null){
            auditSameCamera++;if(revision!=lastRevision)auditScene++;
            if(frameData.get(0)!=lastLights.get(0))auditStatic++;
            if(frameData.get(1)!=lastLights.get(1))auditSurface++;
            if(frameData.get(2)!=lastLights.get(2))auditDynamic++;
            if(frameData.get(3)!=lastLights.get(3))auditNative++;
        }
        if (!Boolean.getBoolean("mcvulkanrt.disableMaskReuse") && sameCamera
                && revision == lastRevision && environment.equals(lastEnvironment) && fog.equals(lastFog)
                && frameData == lastLights && features.primitives() == lastPrimitives) {
            if(prepareOnly)return;
            if(presenter.presentCached(width,height)){
                reusedFrames++; deliveredFrames++;
                RenderStatus.active(terrain.sections().size(), (System.nanoTime() - started) / 1_000_000.0);
                return;
            }
        }
        var requested=directPlan(width,height,environment,dynamic);
        lastCamera = null;
        var projection = ExactProjectionState.builder(width, height)
                .matrixLayout(ExactProjectionState.MatrixLayout.ROW_MAJOR)
                .coordinateSystem(ExactProjectionState.CoordinateSystem.RIGHT_HANDED_NEGATIVE_Z_FORWARD)
                .depthConvention(ExactProjectionState.DepthConvention.ZERO_TO_ONE)
                .cameraToWorld(camera.cameraToWorld()).clipFromView(camera.projection()).build();
        long currentSequence = ++sequence;
        var clock=FrameClock.system();
        if(previousTraceClock!=null)clock=clock.fromPrevious(previousTraceClock);
        var request = RenderFrameRequest.builder(currentSequence, width, height,
                CameraState.exactProjection(projection)).minimumSceneRevision(revision)
                .environment(environment).fog(fog).primitiveBatch(features.primitives())
                .clock(clock).build();
        var attributes=attributes(surfaceData);
        var early=driver.prepare(request,requested,attributes,nativeSources.blocks(lights.getFirst()),nativeSources.dynamic(dynamic),receiverLightRange,timeout);
        previousTraceClock=clock;
        var pending=new PendingRender(terrain,camera,width,height,environment,fog,frameData,request,early,System.nanoTime()-started);
        if(prepareOnly){pendingRender=pending;return;}
        deliver(pending);
    }

    private NativeLightingPublication attributes(ResourceData surfaceData) {
        var response=MinecraftLighting.hostResponse();
        var updates=new java.util.ArrayList<NativeLightingPublication.Instance>();
        if(nativeSceneRevision!=terrainAttributeRevision||nativeSurfaceData!=surfaceData){
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.attributes.scans",1);
            var bytes=surfaceData.bytes().order(java.nio.ByteOrder.LITTLE_ENDIAN);
            var live=new java.util.HashSet<Long>();
            for(var mesh:resident.values())if(mesh.active){
                live.add(mesh.id);
                float visibility=bytes.getFloat(mesh.surfaceKey*4);
                int roles=visibility<-1?0:visibility<0?22:23;
                var value=new NativeLightingPublication.Instance(mesh.id,roles,Math.max(0,visibility),0,1,1,0,0);
                if(!value.equals(nativeInstances.put(mesh.id,value)))updates.add(value);
            }
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.attributes.examinedInstances",live.size());
            nativeInstances.keySet().retainAll(live);nativeSceneRevision=terrainAttributeRevision;nativeSurfaceData=surfaceData;
        }
        boolean responseChanged=response!=nativeResponse;
        if(updates.isEmpty()&&!responseChanged)return null;
        nativeResponse=response;
        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.attributes.instanceUpdates",updates.size());
        if(responseChanged)top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.attributes.hostResponseUpdates",1);
        return new NativeLightingPublication(++nativeGeneration,updates,java.util.List.of(),null,null,responseChanged?response:null);
    }
    static NativeLightingPlan directPlan(int width,int height,EnvironmentState environment,ResourceData dynamic) {
        var b=dynamic.bytes().order(java.nio.ByteOrder.LITTLE_ENDIAN);
        var sun=new NativeLightingPlan.Directional(-environment.sunDirectionX(),-environment.sunDirectionY(),-environment.sunDirectionZ(),
                environment.sunIntensity(),1,1,1);
        NativeLightingPlan.Directional moon=b.getFloat(28)>0?new NativeLightingPlan.Directional(
                b.getFloat(16),b.getFloat(20),b.getFloat(24),b.getFloat(28),.8f,.9f,1):null;
        var style=new NativeLightingStyle(NativeLightingStyle.AdditionMode.HOST_RESPONSE_PARTIAL_SKY_V1,0,0,.55f,.18f,.8f,.9f,1,0,255,1);
        return new NativeLightingPlan(width,height,java.util.Set.of(NativeLightingPlan.Signal.DIRECT_GAIN),0,6,0,style,sun,moon)
                .withEncoding(NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8)
                .withDirectAlphaMode(NativeLightingPlan.DirectAlphaMode.RECONSTRUCTION_COVERAGE_V1);
    }

    private void deliver(PendingRender pending){
        var terrain=pending.terrain();var camera=pending.camera();int width=pending.width(),height=pending.height();
        var request=pending.request();long currentSequence=request.sequence();long started=System.nanoTime();
        try {
            // Dynamic light/sky changes must not carry a stationary old shadow.
            // The local current-ray stencil validates selection churn; actual source edits reset history.
            boolean movingSources=top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.hasMovingSources();
            presenter.frameCamera(camera,compatibleShadowSky(pending.environment(),lastEnvironment)
                && motionLightRevision==lightRevision && motionSourceRevision==OffscreenTerrain.sourceRevision()
                && lastLights!=null && (pending.lights().get(2)==lastLights.get(2) || (!movingSources&&!motionHadSources)));
            long deliveryStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            var packet=driver.complete(pending.gpu());
            request=packet.request();revision=request.minimumSceneRevision();
            boolean presented;
            try(var lease=packet.lease()){
                features.submitted(request.primitiveBatch());
                presented=presenter.present(lease);
            }
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("shared.traceDelivery",deliveryStarted);
            if (!presented) {
                RenderStatus.waiting("等待窗口颜色附件就绪");
                return;
            }
            deliveredFrames++;
            tracedFrames++;
            motionLightRevision=lightRevision;motionSourceRevision=OffscreenTerrain.sourceRevision();motionHadSources=movingSources;

            lastCamera = camera; lastRevision = request.minimumSceneRevision(); lastEnvironment = pending.environment(); lastFog = pending.fog(); lastLights = pending.lights(); lastPrimitives=request.primitiveBatch();
            RenderStatus.active(terrain.sections().size(), (pending.preparationNanos()+System.nanoTime()-started) / 1_000_000.0);
            if (!reported) {
                MCVulkanRTClient.LOG.info("First RT terrain delivered: sequence={}, revision={}, sections={}, native={}x{}, shadow={}x{}",
                        currentSequence, revision, resident.size(), camera.width, camera.height, width, height);
                reported = true;
            }
        } finally {
            // Even failure/interruption must return exclusive API ownership before bridge close.
            if(pending.gpu()!=null)retirePending();
        }
    }

    private void synchronize(TerrainFrame terrain, RenderPhaseEvent phase) {
        long syncStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        if(churn!=null)churn.begin();
        var transaction = SceneTransaction.builder(revision + 1);
        boolean changed = false;
        if (atlasRevision != atlas.generation()) {
            transaction.resetScene();
            nativeInstances.clear();nativeSceneRevision=-1;nativeResponse=null;
            resident.clear(); locations.clear(); wanted.clear(); cacheBudget.reset(); terrainReuse.reset();
            selectedTerrainBytes = lastTerrainSeen = 0;checkedSourceRevision=Long.MIN_VALUE;
            if(churn!=null){churn.clear();churn.begin();}
            surfaces.reset();features.resetAssets();
            // The producer owns physical occlusion; Minecraft retains its color/lightmap equation.
            transaction.upsert(MaterialAsset.builder(1).doubleSided(false).build());
            changed = true;
        }
        boolean atlasAssetsChanged=atlas.publish(transaction);
        changed |= atlasAssetsChanged;
        long now = System.nanoTime();
        long offscreenCacheBytes = cacheBudget.observe(selectedTerrainBytes, OffscreenTerrain.stationaryStorage(now));
        if (churn != null || !terrainReuse.matches(terrain.sections(), offscreenCacheBytes, now)) {
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.terrainSelectionFull", 1);
            wanted.clear();
            activations.clear();
            surfaces.begin();
            int lightMinX = Integer.MAX_VALUE, lightMinY = lightMinX, lightMinZ = lightMinX;
            int lightMaxX = Integer.MIN_VALUE, lightMaxY = lightMaxX, lightMaxZ = lightMaxX;
            long selectedBytes = 0;
            for (var s : terrain.sections()) {
                if (!wanted.add(s.mesh().id)) continue;
                ResidentMesh retained = resident.getAndMoveToLast(s.mesh().id);
                if (retained == null) {
                    var previous = locations.get(new MeshLocation(s.x(), s.y(), s.z(), s.mesh().layer));
                    retained = new ResidentMesh(s, previous, previous == null ? surfaces.allocate() : previous.surfaceKey);
                    // A native recompile replaces content, not the section's renderer identity.
                    // Stable IDs let the API reuse unchanged geometry/BLAS and upload only dirty attributes.
                    boolean exactShadowInputs=previous!=null&&MeshConverter.sameShadowInputs(previous.source,s.mesh());
                    if(churn!=null){
                        long auditStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
                        if(previous==null)churn.cold(retained.location,s.mesh().id,retained.id,s.mesh(),
                                OffscreenTerrain.sourceState(s.mesh(),s.x(),s.y(),s.z()).name(),MeshConverter::sameShadowInputs);
                        else churn.replaced(previous.sourceId,exactShadowInputs);
                        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("scene.churnAudit",auditStarted);
                    }
                    if (!exactShadowInputs) {
                        long convertStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
                        transaction.upsert(MeshConverter.convert(s.mesh(), atlas, retained.id));
                        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("scene.terrainConvert",convertStarted);
                        phase.meshUploads++; changed = true;
                    } else {
                        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count(
                                "scene.exactTerrainRecompilesRetained", 1);
                    }
                    if (previous != null) {
                        resident.remove(previous.sourceId);
                        phase.meshReplacements++;
                    }
                    locations.put(retained.location, retained);
                    resident.put(s.mesh().id, retained);
                }
                if(churn!=null)churn.wanted(retained.sourceId);
                retained.lastSeen = now;
                retained.selected = true;
                if (!retained.active) activations.put(retained.id, retained);
                selectedBytes += retained.estimatedBytes;
                surfaces.select(retained.surfaceKey, s.visibility()<0?-1f:s.visibility());
                if(s.visibility()<0)continue;
                var bounds = retained.lightRange;
                lightMinX = Math.min(lightMinX, bounds.minX()); lightMinY = Math.min(lightMinY, bounds.minY());
                lightMinZ = Math.min(lightMinZ, bounds.minZ()); lightMaxX = Math.max(lightMaxX, bounds.maxX());
                lightMaxY = Math.max(lightMaxY, bounds.maxY()); lightMaxZ = Math.max(lightMaxZ, bounds.maxZ());
            }
            receiverLightRange = new BlockLightIndex.SectionRange(lightMinX, lightMinY, lightMinZ, lightMaxX, lightMaxY, lightMaxZ);
            offscreenCacheBytes = cacheBudget.observe(selectedBytes, OffscreenTerrain.stationaryStorage(now));
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.cacheSelectedBytes", selectedBytes);
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.cacheBudgetBytes", offscreenCacheBytes);
            long sourceRevision=OffscreenTerrain.sourceRevision();
            boolean sourcesChanged=checkedSourceRevision!=sourceRevision;
            long offscreenBytes = 0;
            long warmInstanceBytes = 0;
            long nextExpiry = Long.MAX_VALUE;
            var expired = resident.long2ObjectEntrySet().fastIterator();
            while (expired.hasNext()) {
                var entry = expired.next();
                ResidentMesh retained = entry.getValue();
                // Every wanted entry was moved to the tail during selection. Inactive entries
                // are a contiguous prefix: do not scan thousands of selected entries again.
                if (wanted.contains(entry.getLongKey())) break;
                if (retained.selected) { retained.lastSeen = lastTerrainSeen; retained.selected = false; }
                if (sourcesChanged && !OffscreenTerrain.retainsSource(retained.source,retained.location.x,retained.location.y,retained.location.z)) {
                    if(churn!=null)auditRetirement(retained,false);
                    if (retained.active) transaction.removeInstance(retained.id);
                    transaction.removeMesh(retained.id); expired.remove(); changed = true;
                    phase.meshRemovals++;
                    top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.terrainRetired.source",1);
                    surfaces.release(retained.surfaceKey);
                    locations.remove(retained.location, retained);
                } else {
                    offscreenBytes += retained.estimatedBytes;
                    if (retained.active) {
                        if (retained.expired(now)) {
                            // Age retires only the warm TLAS instance, never a still-valid BLAS.
                            transaction.removeInstance(retained.id);retained.active=false;changed=true;
                            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.instanceDeactivations.age",1);
                        } else {
                            nextExpiry = Math.min(nextExpiry, retained.lastSeen + CACHE_GRACE_NS + 1);
                            warmInstanceBytes += retained.estimatedBytes;
                        }
                    }
                }
            }
            // Preserve the original small TLAS warm set. The larger cache owns only assets/BLAS,
            // so camera churn does not turn thousands of inactive instances into per-frame work.
            var warm = resident.long2ObjectEntrySet().fastIterator();
            while (warmInstanceBytes > inactiveInstanceBytes && warm.hasNext()) {
                var entry = warm.next();
                if (wanted.contains(entry.getLongKey())) break;
                var retained = entry.getValue();
                if (!retained.active) continue;
                transaction.removeInstance(retained.id); retained.active = false; changed = true;
                warmInstanceBytes -= retained.estimatedBytes;
                top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.instanceDeactivations", 1);
            }
            // A camera turn can hide a whole working set without invalidating any native mesh.
            // Keep a bounded pair of peak selected sets for their native source lifetime.
            // Access order evicts only inactive assets; all current receivers and casters stay resident.
            var oldest = resident.long2ObjectEntrySet().fastIterator();
            while (offscreenBytes > offscreenCacheBytes && oldest.hasNext()) {
                var entry = oldest.next();
                if (wanted.contains(entry.getLongKey())) break;
                ResidentMesh retained = entry.getValue();
                offscreenBytes -= retained.estimatedBytes;
                if(churn!=null)auditRetirement(retained,true);
                locations.remove(retained.location, retained);
                if (retained.active) transaction.removeInstance(retained.id);
                transaction.removeMesh(retained.id); oldest.remove(); changed = true;
                phase.meshRemovals++;
                top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.terrainRetired.budget",1);
                surfaces.release(retained.surfaceKey);
            }
            // Only newly selected/dormant identities need activation; do not rescan all residents.
            for (var retained : activations.values()) {
                transaction.upsert(retained.instance());
                retained.active = true;
                phase.newInstances++; changed = true;
                top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.instanceActivations", 1);
            }
            checkedSourceRevision=sourceRevision;
            selectedTerrainBytes = selectedBytes;
            terrainReuse.capture(terrain.sections(), offscreenCacheBytes, nextExpiry);
        } else {
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.terrainSelectionReuse", 1);
        }
        lastTerrainSeen = now;
        boolean featureAssetsChanged=features.synchronize(transaction);
        changed |= featureAssetsChanged;
        if (changed) {
            phase.sceneApplied = true;
            long applyStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            long buildStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            var mutation=transaction.build();
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("scene.transactionBuild",buildStarted);
            long apiStarted=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
            String auditApplyClass=churn==null?null:
                    !mutation.upserts().meshes().isEmpty()||!mutation.upserts().instances().isEmpty()?"geometryUpsert":
                    mutation.removals().meshIds().hasRemaining()?"retireOnly":"assetsOnly";
            driver.apply(mutation); revision=mutation.revision();
            // Texture and feature geometry updates do not change terrain instance attributes.
            if(mutation.reset()||!mutation.upserts().instances().isEmpty()||mutation.removals().instanceIds().hasRemaining())
                terrainAttributeRevision++;
            if(churn!=null){
                top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("scene.apiApply."+auditApplyClass,apiStarted);
                top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.churn.apply."+auditApplyClass,1);
                if(atlasAssetsChanged)top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.churn.apply.atlasAssetsChanged",1);
                if(featureAssetsChanged)top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.churn.apply.featureAssetsChanged",1);
            }
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("scene.apiApply",apiStarted);
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("shared.sceneApply",applyStarted);
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.apply.calls",1);
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.apply.meshUpserts",mutation.upserts().meshes().size());
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.apply.instanceUpserts",mutation.upserts().instances().size());
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.count("scene.apply.meshRemovals",mutation.removals().meshIds().remaining());
            atlasRevision = atlas.generation();
            atlas.accepted();
        }
        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("scene.synchronizeInclusive",syncStarted);
    }

    private void auditRetirement(ResidentMesh retained,boolean budget){
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        var location=retained.location;
        churn.retire(location,retained.sourceId,retained.id,retained.source,
                OffscreenTerrain.sourceState(retained.source,location.x,location.y,location.z).name(),budget,retained.estimatedBytes);
        top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("scene.churnAudit",started);
    }

    private java.util.List<ResourceData> lights() {
        var index = ClientBlockLights.index();
        boolean disabled = Boolean.getBoolean("mcvulkanrt.localLightsDisabled");
        if (lightRevision != index.revision() || lightsDisabled != disabled) {
            try (var phase = new RenderPhaseEvent("light-upload-build")) {
                // Source lifetime belongs to the loaded world, not the current receiver selection.
                var packed = (disabled ? new BlockLightIndex() : index).pack();
                lightData = java.util.List.of(new ResourceData(java.nio.ByteBuffer.wrap(packed.bytes())
                        .order(java.nio.ByteOrder.LITTLE_ENDIAN)));
                lightRevision = index.revision();
                lightsDisabled = disabled;
                phase.payloadBytes = packed.bytes().length;
                phase.selectedLights = packed.sources(); phase.indexedLights = index.sourceCount();
            }
        }
        return lightData;
    }

    private static final class ResidentMesh {
        final long id, sourceId;
        final int surfaceKey;
        final MeshLocation location;
        final TerrainMesh source;
        final long estimatedBytes;
        final AffineTransform transform;
        final BlockLightIndex.SectionRange lightRange;
        SceneInstance instance;
        boolean active;
        boolean selected;
        long lastSeen;
        ResidentMesh(TerrainFrame.Section section, ResidentMesh previous, int surfaceKey) {
            TerrainMesh mesh = section.mesh();
            this.surfaceKey = surfaceKey;
            sourceId = mesh.id;
            id = previous == null ? sourceId : previous.id;
            if (previous != null) {
                instance = previous.instance;
                active = previous.active;
            }
            location = new MeshLocation(section.x(), section.y(), section.z(), mesh.layer);
            transform = new AffineTransform(new float[]{1, 0, 0, location.x, 0, 1, 0, location.y, 0, 0, 1, location.z});
            source = mesh;
            // Match the shader's +/- one-section query around every possible hit position.
            // Actual vertices may extend outside their nominal 16-block section.
            lightRange = new BlockLightIndex.SectionRange(
                    lightSection(location.x, mesh.minX, -1), lightSection(location.y, mesh.minY, -1),
                    lightSection(location.z, mesh.minZ, -1), lightSection(location.x, mesh.maxX, 1),
                    lightSection(location.y, mesh.maxY, 1), lightSection(location.z, mesh.maxZ, 1));
            // Conservative accounting for the owned native source, API arrays and GPU geometry;
            // this limits extra offscreen assets, rather than claiming exact VRAM.
            estimatedBytes = mesh.vertexCount * 96L + mesh.indexCount() * 16L + mesh.ownedArrayBytes();
        }
        boolean expired(long now) { return now - lastSeen > CACHE_GRACE_NS; }
        SceneInstance instance() {
            if (instance == null) {
                instance = SceneInstance.builder(id, id).transform(transform).visibilityMask(location.layer().translucent()?2:3).build();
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

    private void cancelPending(){
        var pending=pendingRender;pendingRender=null;
        if(pending!=null&&pending.gpu()!=null)retirePending();
    }
    private void retirePending(){
        var packet=driver.retire();
        if(packet!=null){
            // A cancelled presentation still submitted its exact native scene and
            // feature poses. Carry both forward before synchronizing the next frame.
            revision=packet.request().minimumSceneRevision();
            features.submitted(packet.request().primitiveBatch());
        }
    }
    @Override public void close() {
        Throwable failure=cleanup(null,this::cancelPending);
        if(AUDIT_REUSE&&auditSameCamera>0){
            MCVulkanRTClient.LOG.info("V4_REUSE_INVALIDATION: sameCamera={}, scene={}, blockLights={}, surfaces={}, dynamicLights={}, nativeResponse={}",
                auditSameCamera,auditScene,auditStatic,auditSurface,auditDynamic,auditNative);
            auditSameCamera=auditScene=auditStatic=auditSurface=auditDynamic=auditNative=0;
        }
        failure=cleanup(failure,presenter::close);
        if (driver != null)failure=cleanup(failure,()->{driver.close();driver=null;});
        nativeInstances.clear();nativeSources.reset();nativeGeneration=terrainAttributeRevision=0;nativeSceneRevision=-1;nativeSurfaceData=null;nativeResponse=null;previousTraceClock=null;
        lastCamera = null; lastLights = null; lastEnvironment = null; lastFog = null; lastRevision = -1; lastPrimitives=null;
        receiverLightRange = null;
        surfaces.reset(); frameData = java.util.List.of(); cacheBudget.reset(); activations.clear(); terrainReuse.reset();
        selectedTerrainBytes = lastTerrainSeen = 0;checkedSourceRevision=Long.MIN_VALUE;
        if(churn!=null)churn.clear();
        failure=cleanup(failure,atlas::close);failure=cleanup(failure,features::close);
        resident.clear(); locations.clear(); wanted.clear(); revision = 0; sequence = 0; atlasRevision = -1; lightRevision = -1; lightData = java.util.List.of(); reported = false;
        if(failure instanceof RuntimeException e)throw e;
        if(failure instanceof Error e)throw e;
    }
    private static Throwable cleanup(Throwable failure,Runnable release){
        try{release.run();}catch(RuntimeException|Error e){if(failure==null)return e;failure.addSuppressed(e);}
        return failure;
    }
}
