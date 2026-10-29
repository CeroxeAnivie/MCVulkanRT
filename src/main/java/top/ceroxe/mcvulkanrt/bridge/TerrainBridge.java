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
    private static Object world;
    private static final List<TerrainFrame.Section> selected = new ArrayList<>();
    private static List<TerrainFrame.Section> previousSelection=List.of();
    private static int candidateStart;
    private static int candidateX,candidateY,candidateZ;
    private static float candidateVisibility;
    private static boolean complete;
    private static Sink sink;
    private static EnvironmentState environment = EnvironmentState.neutral();
    private static DistanceFogState fog = DistanceFogState.disabled();

    public interface Sink extends AutoCloseable {
        default void prepare() {}
        default void prepareFrame(TerrainFrame terrain,CameraFrame camera) {}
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
        var target=Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if(handProjection!=null) camera=CameraFrame.create(++projectionSequence,target.width,target.height,handProjection,
                state.viewRotationMatrix,state.pos.x,state.pos.y,state.pos.z);
        FeatureGeometry.beginHand(state);
    }
    public static void endHand() { handPass=false;FeatureGeometry.end(); }
    public static void lighting(LevelRenderState state) {
        var sky = state.skyRenderState;
        int color = sky.skyColor;
        float angle = sky.sunAngle;
        float daylight = sky.skybox == net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD
                ? Math.max(0, (float)Math.cos(angle)) * sky.rainBrightness : 0;
        float rain=sky.skybox==net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD?clamp(1-sky.rainBrightness):0;
        var atmosphere=top.ceroxe.mcvulkanrt.medium.MediumWorld.enabled()
                ? new top.ceroxe.rt.renderer.api.Medium(new top.ceroxe.rt.renderer.api.Rgb(.0003f,.0003f,.0003f),
                    new top.ceroxe.rt.renderer.api.Rgb(.0027f,.0027f,.0027f),top.ceroxe.rt.renderer.api.Rgb.ZERO,rain,1,.55f)
                : top.ceroxe.rt.renderer.api.Medium.vacuum();
        environment = EnvironmentState.builder()
                .skyRadiance(linear((color >>> 16) & 255), linear((color >>> 8) & 255), linear(color & 255))
                .ambientIntensity(.25f).sunDirection((float)Math.sin(angle), -(float)Math.cos(angle), 0)
                .sunRadiance(1f, .95f, .85f).sunIntensity(daylight).cameraMedium(atmosphere).build();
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
    private static float linear(int value) { float s = value / 255f; return s <= .04045f ? s / 12.92f : (float)Math.pow((s + .055f) / 1.055f, 2.4); }
    public static EnvironmentState environment() { return environment; }
    public static DistanceFogState fog() { return fog; }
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
    public static void beginSelection() { selected.clear(); complete = true; frame = null; }
    public static void beginSection(SectionRenderDispatcher.RenderSection section) {
        candidateStart = selected.size();
        var origin = section.getRenderOrigin();
        candidateX=origin.getX();candidateY=origin.getY();candidateZ=origin.getZ();candidateVisibility=1;
    }
    /** Borrow the native selection result instead of repeating all GPU-buffer lookups. */
    public static void selectLayer(SectionMesh mesh,ChunkSectionLayer layer,SectionMesh.SectionDraw draw,
            SectionRenderDispatcher.RenderSectionBufferSlice slice) {
        if(draw==null||slice==null||(draw.hasCustomIndexBuffer()&&slice.indexBuffer()==null)) return;
        if (!(mesh instanceof CompiledTerrain terrain)||!terrain.mcvulkanrt$complete()) {complete=false;return;}
        TerrainMesh cpuMesh=terrain.mcvulkanrt$meshes().get(layer);
        if(cpuMesh==null||cpuMesh.indexCount()!=draw.indexCount()) {complete=false;return;}
        selected.add(cpuMesh.section(candidateX,candidateY,candidateZ,candidateVisibility));
    }
    public static void visibility(float value) {
        candidateVisibility=value;
        if (value == 1f) return;
        for (int i = candidateStart; i < selected.size(); i++) {
            var s = selected.get(i);
            selected.set(i, s.mesh().section(s.x(), s.y(), s.z(), value));
        }
    }
    public static void endSelection() {
        boolean same=selected.size()==previousSelection.size();
        for(int i=0;same&&i<selected.size();i++) same=selected.get(i)==previousSelection.get(i);
        if(!same) previousSelection=List.copyOf(selected);
        frame = new TerrainFrame(++frameSequence, complete, previousSelection);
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
    private static void failed(Throwable failure) {
        MCVulkanRTClient.LOG.error("Terrain bridge stopped; original terrain remains available", failure);close();RenderStatus.failed();
    }
    public static void afterOpaque() {
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.BRIDGE)) {
        var client = Minecraft.getInstance();
        updateWorld();
        if (sink == null) return;
        try {
            if(!handPass) top.ceroxe.mcvulkanrt.medium.MediumWorld.prepareFrame();
            if (frame == null || !frame.complete() || camera == null || client.level == null) {
                RenderStatus.waiting("等待完整场景"); return;
            }
            if(handPass) sink.renderHands(frame,camera,FeatureGeometry.snapshot());
            else sink.render(frame, camera);
        }
        catch (RuntimeException | LinkageError failure) {
            failed(failure);
        }

        }
    }
    public static void reset() {
        if (sink != null) sink.close();
        frame = null; camera = null; finalProjection = null; handProjection=null;handPass=false; world = null; selected.clear();previousSelection=List.of();
        FeatureGeometry.end();
        RenderStatus.waiting("等待世界");
    }
    public static void close() {
        if (sink != null) { sink.close(); sink = null; }
        frame=null;selected.clear();previousSelection=List.of();
    }
}
