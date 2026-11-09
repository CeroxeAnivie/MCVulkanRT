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
    private static long projectionSequence, frameSequence;
    private static CameraFrame camera;
    private static TerrainFrame frame;
    private static Object world;
    private static final List<TerrainFrame.Section> selected = new ArrayList<>();
    private static final ChunkSectionLayer[] CAPTURED_LAYERS = {ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT};
    private static boolean worldPresented;
    private static boolean resourceReloading;
    public static boolean worldPresented(){return worldPresented;}
    public static void beginWorld(){worldPresented=false;}
    private static int candidateStart;
    private static boolean complete;
    private static Sink sink;
    private static EnvironmentState environment = EnvironmentState.neutral();
    private static DistanceFogState fog = DistanceFogState.disabled();

    public interface Sink extends AutoCloseable {
        default void prepare(TerrainFrame terrain,CameraFrame camera) {}
        void render(TerrainFrame terrain, CameraFrame camera);
        @Override void close();
    }
    private TerrainBridge() {}
    public static void install(Sink value) { close(); sink = value; }
    public static void projection(Matrix4fc value) { finalProjection = new Matrix4f(value); projectionSequence++; }
    public static void lighting(LevelRenderState state) {
        var sky = state.skyRenderState;
        int color = sky.skyColor;
        float angle = sky.sunAngle;
        float daylight = sky.skybox == net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD
                ? Math.max(0, (float)Math.cos(angle)) * sky.rainBrightness : 0;
        environment = EnvironmentState.builder()
                .skyRadiance(linear((color >>> 16) & 255), linear((color >>> 8) & 255), linear(color & 255))
                .ambientIntensity(.25f).sunDirection((float)Math.sin(angle), -(float)Math.cos(angle), 0)
                .sunRadiance(1f, .95f, .85f).sunIntensity(daylight).build();
        float moonAngle=sky.moonAngle;
        float phase=(1f+(float)Math.cos(sky.moonPhase.index()*Math.PI/4))*.5f;
        float moonlight=sky.skybox==net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD
                ? Math.max(0,(float)Math.cos(moonAngle))*sky.rainBrightness*phase : 0;
        top.ceroxe.mcvulkanrt.lighting.ClientDynamicLights.moon(-(float)Math.sin(moonAngle),(float)Math.cos(moonAngle),0,moonlight);
        OffscreenTerrain.lighting(-(float)Math.sin(angle),(float)Math.cos(angle),0,daylight>0,
                -(float)Math.sin(moonAngle),(float)Math.cos(moonAngle),0,moonlight>0);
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
    public static void select(SectionRenderDispatcher.RenderSection section, SectionMesh mesh, SectionRenderDispatcher dispatcher) {
        candidateStart = selected.size();
        var origin = section.getRenderOrigin();
        for (var layer : CAPTURED_LAYERS) {
            var draw = mesh.getSectionDraw(layer);
            var slice = dispatcher.getRenderSectionSlice(mesh, layer);
            if (draw == null || slice == null || (draw.hasCustomIndexBuffer() && slice.indexBuffer() == null)) continue;
            if (!(mesh instanceof CompiledTerrain terrain) || !terrain.mcvulkanrt$complete()) { complete = false; continue; }
            TerrainMesh cpuMesh = terrain.mcvulkanrt$meshes().get(layer);
            if (cpuMesh == null || cpuMesh.indexCount() != draw.indexCount()) { complete = false; continue; }
            selected.add(cpuMesh.section(origin.getX(), origin.getY(), origin.getZ(), layer.translucent()?-1:1));
        }
    }
    public static void visibility(float value) {
        if (value == 1f) return;
        for (int i = candidateStart; i < selected.size(); i++) {
            var s = selected.get(i);
            if(s.visibility()<0)continue;
            selected.set(i, s.mesh().section(s.x(), s.y(), s.z(), value));
        }
    }
    public static void endSelection() {
        OffscreenTerrain.append(selected);
        frame = new TerrainFrame(++frameSequence, complete, selected);
        if(!resourceReloading&&frame.complete()&&camera!=null&&sink!=null&&Minecraft.getInstance().level==world&&world!=null) {
            try{sink.prepare(frame,camera);}
            catch(RuntimeException|LinkageError failure){MCVulkanRTClient.LOG.error("Early current-frame RT preparation failed",failure);close();RenderStatus.failed();}
        }
    }
    public static void afterOpaque() {
        var client = Minecraft.getInstance();
        if (client.level != world) { world = client.level; frame = null; if (sink != null) sink.close(); }
        if (sink == null) return;
        if (resourceReloading) { RenderStatus.waiting("等待资源与区块同步"); return; }
        if (frame == null || !frame.complete() || camera == null || client.level == null) {
            RenderStatus.waiting("等待完整场景"); return;
        }
        try { long delivered=top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.deliveredFrames();
            sink.render(frame, camera);worldPresented=top.ceroxe.mcvulkanrt.renderer.TerrainRenderer.deliveredFrames()>delivered; }
        catch (RuntimeException | LinkageError failure) {
            MCVulkanRTClient.LOG.error("Terrain bridge stopped; original terrain remains available", failure); close();
            RenderStatus.failed();
        }
    }
    /** Atlas UVs change before vanilla retires the compiled terrain using the old layout. */
    public static void beginResourceReload() {
        resourceReloading = true;
        reset();
        MCVulkanRTClient.LOG.info("RT_RESOURCE_HANDOFF: atlasReplacing=true, waitingForNativeGeometry=true");
    }
    /** Called only after vanilla has replaced its compiler, cleared uploads and retired the old ViewArea. */
    public static void endResourceReload() {
        if (!resourceReloading) return;
        resourceReloading = false;
        frame = null;
        selected.clear();
        MCVulkanRTClient.LOG.info("RT_RESOURCE_HANDOFF: nativeGeometryInvalidated=true, automaticResume=true");
    }
    public static void reset() {
        if (sink != null) sink.close();
        frame = null; camera = null; finalProjection = null; world = null; selected.clear();
        RenderStatus.waiting("等待世界");
    }
    public static void close() { if (sink != null) { sink.close(); sink = null; } }
}
