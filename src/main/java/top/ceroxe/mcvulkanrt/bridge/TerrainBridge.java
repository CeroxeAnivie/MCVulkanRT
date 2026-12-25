package top.ceroxe.mcvulkanrt.bridge;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.NativeLightingPlan;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderStatus;
import top.ceroxe.mcvulkanrt.mixin.FogRendererAccess;

/** The render thread owns selection, camera pairing, lifecycle and delivery. */
public final class TerrainBridge {
    private static Matrix4f finalProjection;
    private static long projectionSequence, frameSequence;
    private static CameraFrame camera;
    private static TerrainFrame frame;
    private static Object world;
    private static final List<TerrainFrame.Section> selected = new ArrayList<>();
    private static boolean worldPresented;
    private static boolean opaqueReached;
    private static boolean tookOver;
    private static int missedStreak;
    private static long missedAfterTakeover;
    private static boolean resourceReloading;
    /** True once RTXPT has composited lighting into this world render. Cleared on presentation failure. */
    public static boolean worldPresented(){return worldPresented;}
    private static void clearPresentedWorld() {
        worldPresented = false;
        FrameGenerationInputs.invalidate();
    }
    public static void afterOpaqueFeatures() { WorldAtmosphere.atmosphere(); }
    /** Number of unlit world frames after an initial take-over, excluding normal startup. */
    public static long missedAfterTakeover(){return missedAfterTakeover;}
    public static void beginWorld(){worldPresented=false;opaqueReached=false;TerrainDiffuseReceiver.beginFrame();}
    public static boolean writesDiffuseReceiver(){return !resourceReloading&&sink!=null&&frame!=null&&frame.complete()&&sink.requiresDiffuseMaterial(frame);}
    public static boolean capturesVisibleSurface(){return sink!=null&&sink.capturesVisibleSurface();}
    static boolean alignedLightingGrid(int width,int height){return sink!=null&&sink.alignedLightingGrid(width,height);}
    static boolean hasOpticalReceivers(){return frame!=null&&!frame.optics().resident().isEmpty();}
    private static boolean complete;
    private static Sink sink;
    private static Sink pendingShutdown;
    private static boolean clientStarted;
    private static EnvironmentState environment = EnvironmentState.neutral();
    private static float rainAmount;
    private static NativeLightingPlan.Directional moonlight;
    private static DistanceFogState fog = DistanceFogState.disabled();
    private static boolean underwaterExterior;

    public interface Sink extends AutoCloseable {
        default void atlasesReady() {}
        default boolean requiresDiffuseMaterial(TerrainFrame frame) { return false; }
        default boolean alignedLightingGrid(int width,int height) { return false; }
        default boolean capturesVisibleSurface() { return false; }
        default void warmup(int framebufferWidth,int framebufferHeight) {}
        default boolean reportWarmup() { return false; }
        default boolean startupReady() { return false; }
        default void resetWorld() { close(); }
        default void prepare(TerrainFrame terrain,CameraFrame camera) {}
        boolean render(TerrainFrame terrain, CameraFrame camera);
        default void commitDisplay() {}
        default void shutdown(){close();}
        @Override void close();
    }
    private TerrainBridge() {}
    public static boolean allowDisplay(){
        if(sink==null)return true;
        try{sink.commitDisplay();return true;}
        catch(RuntimeException|LinkageError failure){stopFailedSink("display-commit",failure);return false;}
    }
    public static void install(Sink value) { close(); sink = value; }
    public static void atlasesReady() {
        if(sink!=null)sink.atlasesReady();
    }
    public static void projection(Matrix4fc value) { finalProjection = new Matrix4f(value); projectionSequence++; }
    public static void lighting(LevelRenderState state) {
        var sky = state.skyRenderState;
        boolean overworld = sky.skybox == net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD;
        int color = sky.skyColor;
        float angle = sky.sunAngle;
        // SkyRenderer rotates +Y by Rx(angle), then Ry(-90°), for both disks.
        float sunX = -(float)Math.sin(angle), sunY = (float)Math.cos(angle);
        float skyFactor = overworld ? MinecraftLighting.skyFactor() : 0f;
        rainAmount = overworld ? clamp(1f - sky.rainBrightness) : 0f;
        // Preserve a single Minecraft-aligned key through rain; the host sky
        // lightmap continues to supply the broad overcast fill.
        float overcastKey = .68f * rainAmount * skyFactor;
        float daylight = overworld ? Math.max(0, sunY) * Math.max(clamp(sky.rainBrightness), overcastKey) : 0f;
        environment = EnvironmentState.builder()
                .skyRadiance(linear((color >>> 16) & 255), linear((color >>> 8) & 255), linear(color & 255))
                .ambientIntensity(.25f * skyFactor).sunDirection(-sunX, -sunY, 0)
                .sunRadiance(1f, .95f, .85f).sunIntensity(daylight).build();
        float moonAngle=sky.moonAngle;
        float moonX=-(float)Math.sin(moonAngle),moonY=(float)Math.cos(moonAngle);
        float phase=(1f+(float)Math.cos(sky.moonPhase.index()*Math.PI/4))*.5f;
        float lunarWeight=overworld ? Math.max(0,moonY)*skyFactor*phase : 0f;
        moonlight=lunarWeight>0 ? new NativeLightingPlan.Directional(moonX,moonY,0,lunarWeight,.8f,.9f,1f) : null;
        top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.moon(moonX,moonY,0,lunarWeight);
        var f = state.cameraRenderState.fogData;
        var air = f.getData(AtmosphericMedium.KEY);
        boolean fogEnabled = FogRendererAccess.mcvulkanrt$fogEnabled();
        fog = fogEnabled ? AtmosphericMedium.frameFog(f, air) : DistanceFogState.disabled();
        underwaterExterior = fogEnabled && air != null && air.underwater();
    }
    private static float clamp(float value) { return Math.clamp(value, 0f, 1f); }
    private static float linear(int value) { float s = value / 255f; return s <= .04045f ? s / 12.92f : (float)Math.pow((s + .055f) / 1.055f, 2.4); }
    public static EnvironmentState environment() { return environment; }
    public static NativeLightingPlan.Directional moonlight() { return moonlight; }
    public static float rainAmount() { return rainAmount; }
    public static DistanceFogState fog() { return fog; }
    public static boolean requiresCameraWaterMedium() { return underwaterExterior; }
    /** Render-thread snapshot for diagnostics; the frame and mesh data are immutable. */
    public static TerrainFrame snapshot() { return frame; }
    public static CameraFrame cameraFrame() { return camera; }
    public static void camera(CameraRenderState state) {
        try {
            var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            if (finalProjection == null) { camera = null; return; }
            camera = CameraFrame.create(projectionSequence, target.width, target.height, finalProjection,
                    state.viewRotationMatrix, state.pos.x, state.pos.y, state.pos.z);
        } catch (RuntimeException failure) { camera = null; }
    }
    public static void beginSelection() { LiquidMedia.beginSelection(); selected.clear(); complete = true; frame = null; }
    /** Vanilla already validated the GPU slice. The resident scene only needs visibility overrides. */
    public static void admitted(SectionMesh mesh,ChunkSectionLayer layer,SectionMesh.SectionDraw draw,
            net.minecraft.core.BlockPos origin,float visibility) {
        if(layer!=ChunkSectionLayer.SOLID&&layer!=ChunkSectionLayer.CUTOUT)return;
        if(!(mesh instanceof CompiledTerrain terrain)||!terrain.mcvulkanrt$complete()){complete=false;return;}
        var cpuMesh=terrain.mcvulkanrt$mesh(layer);
        if(cpuMesh==null||cpuMesh.indexCount()!=draw.indexCount()){complete=false;return;}
        if(visibility!=1f)selected.add(cpuMesh.section(origin.getX(),origin.getY(),origin.getZ(),visibility));
    }
    public static void endSelection() {
        frame = OffscreenTerrain.residentFrame(++frameSequence,complete,selected);
        TerrainDiffuseReceiver.latchDetail();
        if(!resourceReloading&&frame.complete()&&camera!=null&&sink!=null&&Minecraft.getInstance().level==world&&world!=null) {
            try{sink.prepare(frame,camera);}
            catch(RuntimeException|LinkageError failure){stopFailedSink("early-preparation",failure);}
        }
    }
    public static void afterOpaque() {
        CutoutLayers.end();
        try{presentOpaque();}finally{CutoutLayers.recover();}
    }
    private static void presentOpaque(){
        opaqueReached=true;
        var client = Minecraft.getInstance();
        if (client.level != world) {
            boolean replacingExistingWorld=world!=null;
            clearPresentedWorld();
            world = client.level; frame = null; tookOver=false; missedStreak=0;
            if (replacingExistingWorld&&sink != null) {
                sink.resetWorld();
                startupWarmup();
            }
        }
        if (sink == null) return;
        if (resourceReloading) { RenderStatus.waiting("等待资源与区块同步"); return; }
        try {
            if (frame == null || !frame.complete() || camera == null || client.level == null) {
                if (!sink.reportWarmup()) RenderStatus.waiting("等待完整场景");
                return;
            }
            WorldFrameCapture.scene("01-opaque-raster");
            TerrainDiffuseReceiver.captureDiagnostics("01-opaque-raster");
            worldPresented=sink.render(frame, camera);
            CutoutLayers.recover();
            WorldFrameCapture.scene("02-rt-light");
        }
        catch (RuntimeException | LinkageError failure) {
            stopFailedSink("presentation",failure);
            return;
        }
        WorldAtmosphere.lightOpaqueTerrain(finalProjection);
        WorldFrameCapture.scene("03-diffuse-fill");
    }
    /** Account for the final world even if the opaque pass never called the RT hook. */
    public static void endWorld() {
        if(worldPresented){
            if(missedStreak!=0) MCVulkanRTClient.LOG.info("RT_WORLD_FRAME_RESUMED: cameraSequence={}, missedFrames={}",projectionSequence,missedStreak);
            tookOver=true; missedStreak=0;
        }else if(tookOver){
            if(RenderStatus.current().mode()==RenderStatus.Mode.ACTIVE)RenderStatus.waiting("本帧 RT 未接管");
            missedAfterTakeover++;
            if(missedStreak++==0) MCVulkanRTClient.LOG.warn("RT_WORLD_FRAME_UNLIT: cameraSequence={}, opaqueReached={}, reason={}",
                    projectionSequence,opaqueReached,RenderStatus.current().detail());
        }
    }
    private static void stopFailedSink(String phase,Throwable failure) {
        pendingShutdown=sink;sink=null;
        clearPresentedWorld();
        RenderStatus.failed();
        MCVulkanRTClient.LOG.error("RT_WORLD_PRESENTATION_STOPPED: phase={}, cameraSequence={}; original terrain remains available",
                phase,projectionSequence,failure);
        // Do not turn a presentation timeout into a synchronous join on the same GPU task.
        try { retryShutdown(); }
        catch(RuntimeException|LinkageError releaseFailure){MCVulkanRTClient.LOG.error("Could not start RT shutdown",releaseFailure);}
    }
    private static void retryShutdown(){
        if(pendingShutdown==null)return;
        pendingShutdown.shutdown();
        pendingShutdown=null;
    }
    /** Atlas UVs change before vanilla retires the compiled terrain using the old layout. */
    public static void beginResourceReload() {
        resourceReloading = true;
        // The menu renderer owns no world geometry or atlas-derived resources.
        if (world != null) reset();
        else clearPresentedWorld();
        MCVulkanRTClient.LOG.info("RT_RESOURCE_HANDOFF: atlasReplacing=true, waitingForNativeGeometry=true");
    }
    /** Called only after vanilla has replaced its compiler, cleared uploads and retired the old ViewArea. */
    public static void endResourceReload() {
        if (!resourceReloading) return;
        resourceReloading = false;
        frame = null;
        selected.clear();
        startupWarmup();
        MCVulkanRTClient.LOG.info("RT_RESOURCE_HANDOFF: nativeGeometryInvalidated=true, automaticResume=true");
    }
    public static void clientStarted() {
        clientStarted = true;
        startupWarmup();
    }
    public static void startupWarmup() {
        if (!clientStarted || sink == null) return;
        var window = Minecraft.getInstance().getWindow();
        sink.warmup(window.getWidth(), window.getHeight());
    }
    public static boolean startupReady() { return sink != null && sink.startupReady(); }
    public static void reset() {
        clearPresentedWorld();
        fog = DistanceFogState.disabled();
        underwaterExterior = false;
        TerrainDiffuseReceiver.close();
        WorldBounceField.close();
        LiquidMedia.close();
        retryShutdown();
        if (sink != null) sink.resetWorld();
        frame = null; camera = null; finalProjection = null; world = null; selected.clear();
        tookOver=false; missedStreak=0;
        RenderStatus.waiting("等待世界");
    }
    public static void close() {
        clearPresentedWorld();
        TerrainDiffuseReceiver.close();
        LiquidMedia.close();
        retryShutdown();
        if (sink != null) { sink.close(); sink = null; }
    }
    public static void shutdown() {
        clearPresentedWorld();
        clientStarted = false;
        Throwable failure=null;
        if(sink!=null){pendingShutdown=sink;sink=null;}
        for(Runnable release:new Runnable[]{TerrainDiffuseReceiver::close,DrySurfaceAtlas::close,
                LabPbrAtlas::close,WorldBounceField::close,LiquidMedia::close,TerrainBridge::retryShutdown}){
            try{release.run();}catch(RuntimeException|Error e){
                if(failure==null)failure=e;else if(failure!=e)failure.addSuppressed(e);
            }
        }
        frame=null;camera=null;finalProjection=null;world=null;selected.clear();
        if(failure instanceof RuntimeException e)throw e;
        if(failure instanceof Error e)throw e;
    }
}
