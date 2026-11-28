package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.rendertype.OutputTarget;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import java.util.ArrayList;
import java.util.List;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.mcvulkanrt.mixin.RenderTypeAccess;
import top.ceroxe.mcvulkanrt.mixin.RenderSetupAccess;
import top.ceroxe.mcvulkanrt.mixin.TextureBindingAccess;

/** One world-frame scope. Copy the final animated CPU vertices before Minecraft frees them. */
public final class FeatureGeometry {
    public record Material(Identifier texture, boolean doubleSided, boolean blended) {}
    public record Part(Material material, FeatureVertices vertices, int visibilityMask, AffineTransform transform,Object identity) {
        public Part(Material material, FeatureVertices vertices, int visibilityMask, AffineTransform transform) {
            this(material,vertices,visibilityMask,transform,null);
        }
        public Part(Material material, FeatureVertices vertices, int visibilityMask) {
            this(material,vertices,visibilityMask,AffineTransform.identity());
        }
    }
    public record Frame(int x, int y, int z, List<Part> parts, boolean complete) {}
    private record CachedRange(Material material,int mask,com.mojang.blaze3d.vertex.VertexFormat format,
            PrimitiveTopology topology,int count,FeatureVertices vertices) {}
    private static boolean active, complete, handPass;
    private static double cameraX, cameraY, cameraZ;
    private static int x, y, z;
    private static long bytes;
    private static int shadowParts;
    private static volatile int lastWorldShadowParts;
    private static final List<Part> parts = new ArrayList<>();
    private static final List<CachedRange> worldDecodedRanges=new ArrayList<>(),handDecodedRanges=new ArrayList<>();
    private static int decodedRangeIndex;
    private static final long BUDGET = Math.clamp(Long.getLong("mcvulkanrt.featureMiB", 32L), 8, 256) * 1048576;
    private FeatureGeometry() {}
    public static void begin(CameraRenderState camera) {
        handPass=false;
        active = true; complete = true; parts.clear(); bytes = 0; RigidFeatureCapture.clear();
        decodedRangeIndex=0;
        shadowParts = 0; ModelPartGeometry.beginFrame();
        cameraX = camera.pos.x; cameraY = camera.pos.y; cameraZ = camera.pos.z;
        x = (int)Math.floor(cameraX / 16) * 16; y = (int)Math.floor(cameraY / 16) * 16;
        z = (int)Math.floor(cameraZ / 16) * 16;
    }
    public static void beginHand(CameraRenderState camera) { begin(camera);handPass=true; }
    public static void end() {
        if (!handPass) lastWorldShadowParts = shadowParts;
        var decodedRanges=handPass?handDecodedRanges:worldDecodedRanges;
        if(decodedRangeIndex<decodedRanges.size())decodedRanges.subList(decodedRangeIndex,decodedRanges.size()).clear();
        active = false; parts.clear(); RigidFeatureCapture.clear();
    }
    public static int lastWorldShadowParts() { return lastWorldShadowParts; }
    public static boolean worldFrame() { return active; }
    public static Frame snapshot() { return new Frame(x, y, z, List.copyOf(parts), complete); }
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
        var setup=((RenderTypeAccess)type).mcvulkanrt$setup();
        var binding=((RenderSetupAccess)(Object)setup).mcvulkanrt$textures().get("Sampler0");
        Identifier texture=binding instanceof TextureBindingAccess access ? access.mcvulkanrt$location() : null;
        return new Material(texture,!type.pipeline().isCull(),type.hasBlending());
    }
    static boolean add(Part part) {
        if (!active || !complete || Boolean.getBoolean("mcvulkanrt.featureGeometryDisabled")) return false;
        if (part.vertices().bytes()>BUDGET-bytes) {
            complete=false;parts.clear();
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.error("World feature geometry exceeds owned CPU budget {}",BUDGET);
            return false;
        }
        bytes+=part.vertices().bytes();parts.add(part);
        if ((part.visibilityMask() & 2) != 0) shadowParts++;
        return true;
    }
    public static void capture(RenderType type, MeshData mesh) {
        capture(type,mesh,handPass?16:2);
    }
    /** A native model omitted from raster visibility can still cast RT shadows. */
    public static void captureShadow(RenderType type, MeshData mesh) { capture(type,mesh,2); }
    private static void capture(RenderType type, MeshData mesh, int visibilityMask) {
        if (!active || !complete || Boolean.getBoolean("mcvulkanrt.featureGeometryDisabled")) return;
        // Non-depth-writing overlays, outlines, text and blended volumes are still native draws.
        // Only solid-phase geometry can be paired with the native depth at this composition point.
        var depth = type.pipeline().getDepthStencilState();
        if (type.isOutline() || depth == null || !depth.writeDepth()
                || (visibilityMask == 3 && type.outputTarget() != OutputTarget.MAIN_TARGET)) return;
        var format = mesh.drawState().format();
        var position = format.getElement("Position");
        if (position == null || position.format() != GpuFormat.RGB32_FLOAT) return;
        var topology = mesh.drawState().primitiveTopology();
        if (topology != PrimitiveTopology.QUADS && topology != PrimitiveTopology.TRIANGLES) return;
        // Lines and flat screen decorations are excluded by topology and normal/UV semantics.
        if (!format.contains("Normal") || !format.contains("UV0")) return;
        var setup = ((RenderTypeAccess)type).mcvulkanrt$setup();
        var binding = ((RenderSetupAccess)(Object)setup).mcvulkanrt$textures().get("Sampler0");
        Identifier texture = binding instanceof TextureBindingAccess access ? access.mcvulkanrt$location() : null;
        try {
            // Reject before allocating the copied attribute arrays, not after crossing the budget.
            long count = mesh.drawState().vertexCount();
            var spans=RigidFeatureCapture.spans((int)count);
            long remaining=count;
            for(var span:spans) if (span.copied()) remaining-=span.end()-span.first();
            long estimate = remaining * 52L + (topology == PrimitiveTopology.QUADS ? remaining / 4 * 6 : remaining) * 4L;
            if (estimate > BUDGET - bytes) throw new IllegalStateException("World feature geometry exceeds owned CPU budget " + BUDGET);
            RigidFeatureCapture.verify(mesh,spans);
            int first=0;
            for (var span:spans) {
                captureRange(type,mesh,texture,visibilityMask,first,span.first());
                if (!span.copied()) captureRange(type,mesh,texture,visibilityMask,span.first(),span.end());
                first=span.end();
            }
            captureRange(type,mesh,texture,visibilityMask,first,(int)count);
        } catch (RuntimeException failure) {
            complete = false; parts.clear();
            top.ceroxe.mcvulkanrt.MCVulkanRTClient.LOG.error("World feature capture incomplete; keep native frame", failure);
        }

    }
    private static void captureRange(RenderType type,MeshData mesh,Identifier texture,int mask,int first,int end) {
        if(first==end) return;
        long started=top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.start();
        try {
        int stride=mesh.drawState().format().getVertexSize();
        var format=mesh.drawState().format();var topology=mesh.drawState().primitiveTopology();int count=end-first;
        var material=new Material(texture,!type.pipeline().isCull(),type.hasBlending());
        var source=mesh.vertexBuffer();double dx=relativeCameraX(),dy=relativeCameraY(),dz=relativeCameraZ();
        var decodedRanges=handPass?handDecodedRanges:worldDecodedRanges;int index=decodedRangeIndex++;
        FeatureVertices vertices;
        if(index<decodedRanges.size()){
            var previous=decodedRanges.get(index);
            if(previous.material().equals(material)&&previous.mask()==mask&&previous.format()==format
                    &&previous.topology()==topology&&previous.count()==count
                    &&previous.vertices().matchesRange(source,format,topology,first,count,dx,dy,dz))vertices=previous.vertices();
            else {vertices=FeatureVertices.decodeRange(source,format,topology,first,count,dx,dy,dz);
                decodedRanges.set(index,new CachedRange(material,mask,format,topology,count,vertices));}
        }else {vertices=FeatureVertices.decodeRange(source,format,topology,first,count,dx,dy,dz);
            decodedRanges.add(new CachedRange(material,mask,format,topology,count,vertices));}
        add(new Part(material,vertices,mask));
        } finally {top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming.end("entity.fallbackDecode",started);}
    }
}
