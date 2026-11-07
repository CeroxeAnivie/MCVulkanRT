package top.ceroxe.mcvulkanrt.bridge;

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
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import top.ceroxe.mcvulkanrt.RenderStatus;

/** The render thread owns selection, camera pairing, lifecycle and delivery. */
public final class TerrainBridge {
    private static Matrix4f finalProjection;
    private static Matrix4f handProjection;
    private static boolean handPass;
    private static long projectionSequence, frameSequence;
    private static CameraFrame camera;
    private static TerrainFrame frame;
    private static final TerrainReceiverSelection receivers = new TerrainReceiverSelection();
    private static final ChunkSectionLayer[] CAPTURED_LAYERS = java.util.Arrays.stream(ChunkSectionLayer.values())
            .filter(layer -> !layer.translucent()).toArray(ChunkSectionLayer[]::new);
    private static Object world;
    private static Sink sink;
    private static boolean worldPresented;
    private static long lastSceneWaitReport;
    private static EnvironmentState environment = EnvironmentState.neutral();
    private static DistanceFogState fog = DistanceFogState.disabled();

    public interface Sink extends AutoCloseable {
        default void prepare() {}
        default void prepareFrame(TerrainFrame terrain,CameraFrame camera) {}
        default void captureBackground() {}
        default boolean presented() { return false; }
        void render(TerrainFrame terrain, CameraFrame camera);
        void renderHands(TerrainFrame terrain, CameraFrame camera, FeatureGeometry.Frame hands);
        @Override void close();
    }
    private TerrainBridge() {}
    public static void install(Sink value) { close(); sink = value; }
    /** Called after the native window/context exists, before a world needs RT. */
    public static void prepare() { if (sink != null) sink.prepare(); }
    public static void projection(Matrix4fc value) { finalProjection = new Matrix4f(value); projectionSequence++; }
    public static void handProjection(Matrix4fc value) { handProjection=new Matrix4f(value); }
    public static void beginHand(CameraRenderState state) {
        handPass=true;
        // Hand geometry keeps Minecraft's independent projection; no second RTXPT scene.
        FeatureGeometry.end();
    }
    public static void endHand() { handPass=false;FeatureGeometry.end(); }
    public static void lighting(LevelRenderState state) {
        var sky = state.skyRenderState;
        float angle = sky.sunAngle;
        float daylight = sky.skybox == net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD
                ? Math.max(0, (float)Math.cos(angle)) * sky.rainBrightness : 0;
        var nextEnvironment = MinecraftLighting.environment(angle, daylight);
        // A zero-energy sun has no direction-dependent contribution. Canonicalize only that
        // irrelevant direction; real sky, weather, sun and moon changes are never quantized.
        if (!nextEnvironment.equals(environment)) environment = nextEnvironment;
        float moonAngle=sky.moonAngle;
        float phase=(1f+(float)Math.cos(sky.moonPhase.index()*Math.PI/4))*.5f;
        float moonlight=sky.skybox==net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD
                ? Math.max(0,(float)Math.cos(moonAngle))*sky.rainBrightness*phase : 0;
        top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.moon(-(float)Math.sin(moonAngle),(float)Math.cos(moonAngle),0,moonlight);
        var f = state.cameraRenderState.fogData;
        fog = DistanceFogState.builder().color(clamp(f.color.x), clamp(f.color.y), clamp(f.color.z))
                .opacity(clamp(f.color.w)).sphericalRange(f.environmentalStart, f.environmentalEnd)
                .cylindricalRange(f.renderDistanceStart, f.renderDistanceEnd).build();
    }
    private static float clamp(float value) { return Math.clamp(value, 0f, 1f); }
    // MC's sky transform points toward the sun; RTXPT expects the light's travel direction.
    static float sunDirectionX(float angle) { return (float)Math.sin(angle); }
    static float sunDirectionY(float angle) { return -(float)Math.cos(angle); }
    public static EnvironmentState environment() { return environment; }
    /** Before native terrain draws: retain MC's already-rendered sky, without any depth mask. */
    public static void captureBackground() {
        worldPresented = false;
        if (sink == null || handPass || !FeatureGeometry.worldFrame()) return;
        try { sink.captureBackground(); }
        catch (RuntimeException | LinkageError failure) { failed(failure); }
    }
    public static DistanceFogState fog() { return fog; }
    /** Only suppress replaced native draws after this frame actually reached the MC target. */
    public static boolean worldPresented() { return worldPresented && !handPass && FeatureGeometry.worldFrame(); }
    /** Render-thread snapshot for diagnostics; the frame and mesh data are immutable. */
    public static TerrainFrame snapshot() { return frame; }
    public static void camera(CameraRenderState state) {
        try {
            var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            if (finalProjection == null) { camera = null; return; }
            camera = CameraFrame.create(projectionSequence, target.width, target.height, finalProjection,
                    state.viewRotationMatrix, state.pos.x, state.pos.y, state.pos.z);
        } catch (RuntimeException failure) { camera = null; }
    }
    public static void beginSelection() { receivers.begin(); CompiledTerrainStream.beginSelection(); frame = null; }
    /** Observe the same mesh, uploaded layer slices and fade that MC is about to rasterize. */
    public static void select(SectionRenderDispatcher.RenderSection section, SectionMesh mesh, SectionRenderDispatcher dispatcher) {
        receivers.beginSection();
        var observed = CompiledTerrainStream.observe(section,mesh);
        for (var layer : CAPTURED_LAYERS) {
            var draw = mesh.getSectionDraw(layer);
            var slice = dispatcher.getRenderSectionSlice(mesh, layer);
            if (draw == null || slice == null || (draw.hasCustomIndexBuffer() && slice.indexBuffer() == null)) continue;
            TerrainFrame.Section capture = null;
            if (observed != null) for (var fact : observed) if (fact.mesh().layer == layer) { capture=fact; break; }
            receivers.add(capture, draw.indexCount());
        }
    }
    public static void visibility(float value) { receivers.visibility(value); }
    /** Called immediately before MC releases the selection/section-upload lock. No API work here. */
    public static void freezeSelection() {
        if (frame == null) frame = receivers.apply(CompiledTerrainStream.snapshot(++frameSequence));
    }
    public static void endSelection() {
        // With no section dispatcher MC takes no lock and invokes no unlock hook.
        // That empty/bootstrap branch still gets one immutable frame, never a previous frame.
        if (frame == null) freezeSelection();
        updateWorld();
        if(sink!=null&&frame!=null&&frame.complete()&&camera!=null&&Minecraft.getInstance().level!=null) {
            try {sink.prepareFrame(frame,camera);}
            catch(RuntimeException|LinkageError failure) {failed(failure);}
        }
    }
    private static void updateWorld() {
        var current=Minecraft.getInstance().level;
        if(current!=world) {
            if(world!=null&&sink!=null) sink.close();
            world=current;
        }
    }
    static void failed(Throwable failure) {
        try { close(); }
        catch (RuntimeException | LinkageError cleanup) {
            if (cleanup != failure) failure.addSuppressed(cleanup);
        }
        RenderStatus.failed();
        MCVulkanRTClient.LOG.error("Terrain bridge stopped; original terrain remains available", failure);
    }
    public static void afterOpaque() {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.BRIDGE)) {
        var client = Minecraft.getInstance();
        updateWorld();
        if (sink == null) return;
        try {
            if (frame == null || !frame.complete() || camera == null || client.level == null) {
                if (top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.deep()) {
                    long now=System.nanoTime();
                    if (now-lastSceneWaitReport>=1_000_000_000L) {
                        lastSceneWaitReport=now;
                        MCVulkanRTClient.LOG.info("RT_SCENE_WAIT: frame={}, complete={}, camera={}, world={}, resident={}, receivers={}, missingCaptures={}, rasterMismatches={}",
                                frame!=null,frame!=null&&frame.complete(),camera!=null,client.level!=null,
                                frame==null?0:frame.sections().size(),frame==null?0:frame.receivers().size(),
                                receivers.missingCaptures(),receivers.rasterMismatches());
                    }
                }
                RenderStatus.waiting("等待完整场景"); return;
            }
            if(handPass) sink.renderHands(frame,camera,FeatureGeometry.snapshot());
            else {
                sink.render(frame, camera);
                worldPresented = sink.presented();
            }
        }
        catch (RuntimeException | LinkageError failure) {
            failed(failure);
        }

        }
    }
    public static void reset() {
        try { if (sink != null) sink.close(); }
        finally { CompiledTerrainStream.clear(); }
        frame = null; camera = null; finalProjection = null; handProjection=null;handPass=false; world = null; worldPresented=false;receivers.clear();
        environment=EnvironmentState.neutral();fog=DistanceFogState.disabled();
        FeatureGeometry.end();
        RenderStatus.waiting("等待世界");
    }
    public static void close() {
        try { if (sink != null) sink.close(); }
        finally { sink=null;frame=null;worldPresented=false;CompiledTerrainStream.clear();receivers.clear(); }
    }
}
