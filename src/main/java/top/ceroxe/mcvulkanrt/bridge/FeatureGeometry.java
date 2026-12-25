package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.MeshData;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.rendertype.OutputTarget;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import top.ceroxe.mcvulkanrt.RenderSettings;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.mcvulkanrt.mixin.RenderTypeAccess;
import top.ceroxe.mcvulkanrt.mixin.RenderSetupAccess;
import top.ceroxe.mcvulkanrt.mixin.TextureBindingAccess;

/** One world-frame scope. Copy the final animated CPU vertices before Minecraft frees them. */
public final class FeatureGeometry {
    public record Material(Identifier texture, boolean doubleSided, PipelineSurface surface) {
        public Material(Identifier texture, boolean doubleSided, boolean blended) {
            this(texture, doubleSided, new PipelineSurface(blended ? top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.TRANSLUCENT
                    : top.ceroxe.rt.renderer.api.MaterialAsset.BlendMode.MASKED, .1f));
        }
    }
    public record Part(Material material, FeatureVertices vertices, int visibilityMask, AffineTransform transform,Object identity) {
        public Part(Material material, FeatureVertices vertices, int visibilityMask, AffineTransform transform) {
            this(material,vertices,visibilityMask,transform,null);
        }
        public Part(Material material, FeatureVertices vertices, int visibilityMask) {
            this(material,vertices,visibilityMask,AffineTransform.identity());
        }
    }
    public record Frame(int x, int y, int z, List<Part> parts, boolean complete) {}
    static final int SHADOW_CASTER = 2;
    private static boolean active, complete;
    private static Frame captured;
    private static double cameraX, cameraY, cameraZ;
    private static int x, y, z;
    private static long bytes;
    private static int shadowParts;
    private static final boolean AUDIT_REUSE=Boolean.getBoolean("mcvulkanrt.cacheAudit");
    private static int auditRangeSamples;
    private static volatile int lastWorldShadowParts;
    private static final List<Part> parts = new ArrayList<>();
    private static final long BUDGET = Math.clamp(Long.getLong("mcvulkanrt.featureMiB", 32L), 8, 256) * 1048576;
    private static final RetainedFeatureCapture worldCapture = new RetainedFeatureCapture(BUDGET);
    private FeatureGeometry() {}
    static boolean captureEnabled() { return RenderSettings.ENTITY_GEOMETRY.enabled(); }
    public static void begin(CameraRenderState camera) {
        active = true; complete = true; captured=null; parts.clear(); bytes = 0; RigidFeatureCapture.clear();
        worldCapture.begin();
        shadowParts = 0; ModelPartGeometry.beginFrame();
        cameraX = camera.pos.x; cameraY = camera.pos.y; cameraZ = camera.pos.z;
        x = (int)Math.floor(cameraX / 16) * 16; y = (int)Math.floor(cameraY / 16) * 16;
        z = (int)Math.floor(cameraZ / 16) * 16;
    }
    public static void end() {
        lastWorldShadowParts = shadowParts;
        worldCapture.end();
        active = false; captured=null; parts.clear(); RigidFeatureCapture.clear();
    }
    public static int lastWorldShadowParts() { return lastWorldShadowParts; }
    public static boolean worldFrame() { return active; }
    /** Vanilla block-entity submits have no EntityRenderState owner. */
    public static void submitFrom(Object owner,Runnable submit) {
        var previous=FeatureCaptureSources.submitting(owner);
        try {submit.run();} finally {FeatureCaptureSources.submitting(previous);}
    }
    // The first read follows finishVertices. A later append (or capture failure)
    // must break the token shared by early submission and opaque presentation.
    public static Frame snapshot() {
        if(captured==null)captured=new Frame(x,y,z,List.copyOf(parts),active&&complete);
        return captured;
    }
    public static int partCount() { return parts.size(); }
    public static long bytes() { return bytes; }
    static double relativeCameraX() { return cameraX-x; }
    static double relativeCameraY() { return cameraY-y; }
    static double relativeCameraZ() { return cameraZ-z; }
    static double absoluteCameraX(){return cameraX;}
    static double absoluteCameraY(){return cameraY;}
    static double absoluteCameraZ(){return cameraZ;}
    public static Material material(RenderType type) {
        var depth=type.pipeline().getDepthStencilState();
        if (type.isOutline() || depth==null || !depth.writeDepth() || type.outputTarget()!=OutputTarget.MAIN_TARGET)
            return null;
        return drawMaterial(type);
    }
    private static Material drawMaterial(RenderType type) {
        var surface = PipelineSurface.of(type.pipeline());
        if (surface == null) return null;
        var setup=((RenderTypeAccess)type).mcvulkanrt$setup();
        var binding=((RenderSetupAccess)(Object)setup).mcvulkanrt$textures().get("Sampler0");
        Identifier texture=binding instanceof TextureBindingAccess access ? access.mcvulkanrt$location() : null;
        return new Material(texture,!type.pipeline().isCull(),surface);
    }
    static boolean add(Part part) {
        if (!active || !complete || !captureEnabled()) return false;
        captured=null;
        if (part.vertices().bytes()>BUDGET-bytes) {
            complete=false;parts.clear();
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.error("World feature geometry exceeds owned CPU budget {}",BUDGET);
            return false;
        }
        bytes+=part.vertices().bytes();parts.add(part);
        if ((part.visibilityMask() & SHADOW_CASTER) != 0) shadowParts++;
        return true;
    }
    public static void capture(RenderType type, MeshData mesh) {
        captureShadow(type, mesh, FeatureCaptureSources.spans());
    }

    public static void captureParticles(SingleQuadParticle.Layer layer, MeshData mesh) {
        if (!active || !complete || !captureEnabled()) return;
        var pipeline = layer.pipeline();
        var depth = pipeline.getDepthStencilState();
        var surface = PipelineSurface.of(pipeline);
        if (depth == null || !depth.writeDepth() || surface == null) return;
        var draw = mesh.drawState();
        int count = draw.vertexCount();
        if (draw.primitiveTopology() != PrimitiveTopology.QUADS || count == 0) return;
        if (count * 58L > BUDGET - bytes) return;
        var material = new Material(layer.textureAtlasLocation(), !pipeline.isCull(), surface);
        captureShadowRange(layer, mesh, material, 0, count, layer);
    }
    /** A native model omitted from raster visibility can still cast RT shadows. */
    static void captureShadow(RenderType type, MeshData mesh, List<RetainedFeatureCapture.Span> sources) {
        if (!active || !complete || !captureEnabled()) return;
        // Non-depth-writing overlays, outlines, text and blended volumes are still native draws.
        // Only solid-phase geometry can be paired with the native depth at this composition point.
        var depth = type.pipeline().getDepthStencilState();
        if (type.isOutline() || depth == null || !depth.writeDepth()) return;
        var format = mesh.drawState().format();
        var position = format.getElement("Position");
        if (position == null || position.format() != GpuFormat.RGB32_FLOAT) return;
        var topology = mesh.drawState().primitiveTopology();
        if (topology != PrimitiveTopology.QUADS && topology != PrimitiveTopology.TRIANGLES) return;
        // Lines and flat screen decorations are excluded by topology and normal/UV semantics.
        if (!format.contains("Normal") || !format.contains("UV0")) return;
        var material = drawMaterial(type);
        if (material == null) return;
        try {
            // Reject before allocating the copied attribute arrays, not after crossing the budget.
            long count = mesh.drawState().vertexCount();
            var spans=RigidFeatureCapture.spans((int)count);
            long remaining=count;
            for(var span:spans) if (span.copied()) remaining-=span.end()-span.first();
            long estimate = remaining * 52L + (topology == PrimitiveTopology.QUADS ? remaining / 4 * 6 : remaining) * 4L;
            if (estimate > BUDGET - bytes) throw new IllegalStateException("World feature geometry exceeds owned CPU budget " + BUDGET);
            RigidFeatureCapture.verify(mesh,spans);
            RetainedFeatureCapture.visitRanges(type,(int)count,topology==PrimitiveTopology.QUADS?4:3,sources,spans,
                    (owner,first,end)->captureShadowRange(type,mesh,material,first,end,owner));
        } catch (RuntimeException failure) {
            complete = false; captured=null; parts.clear();
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.error("World feature capture incomplete; keep native frame", failure);
        }

    }
    private static void captureShadowRange(Object stream, MeshData mesh, Material material, int first, int end, Object owner) {
        if (first == end) return;
        long started = top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
            var draw = mesh.drawState();
            var part=worldCapture.capture(owner, stream, material, mesh.vertexBuffer(), draw.format(), draw.primitiveTopology(),
                    first, end - first, relativeCameraX(), relativeCameraY(), relativeCameraZ(), x, y, z, SHADOW_CASTER);
            if(AUDIT_REUSE && auditRangeSamples<24 && top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.windowActive()){
                auditRangeSamples++;
                top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.info("FEATURE_CAPTURE_RANGE: capture={}, stream={}, owner={}, wholeBatch={}, texture={}, vertices={}",
                        System.identityHashCode(part.identity()),stream.getClass().getName(),owner.getClass().getName(),
                        first==0&&end==draw.vertexCount(),material.texture(),end-first);
            }
            add(part);
        } finally {
            top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("entity.fallbackDecode", started);
        }
    }
}
