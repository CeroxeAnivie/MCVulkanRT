package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.MeshData;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.renderer.rendertype.RenderType;
import top.ceroxe.mcvulkanrt.mixin.BufferBuilderAccess;
import top.ceroxe.rt.renderer.api.AffineTransform;

/** Mark rigid spans in MC's own builder. Decode only the remaining, genuinely deforming vertices. */
public final class RigidFeatureCapture {
    public record Span(int first, int end, FeatureGeometry.Part part) {}
    private static final class Batch {
        final RenderType type;
        final ArrayList<Span> spans = new ArrayList<>();
        Batch(RenderType type) { this.type = type; }
    }
    public record Pending(VertexConsumer builder, int first, FeatureGeometry.Part part) {}
    private static final IdentityHashMap<VertexConsumer, Batch> batches = new IdentityHashMap<>();
    private static final IdentityHashMap<VertexConsumer, Integer> receiverStarts = new IdentityHashMap<>();
    private static Batch flushing;
    private static int capturedParts;
    private static long capturedTotal;
    private static final boolean VERIFY=Boolean.getBoolean("mcvulkanrt.verifyRigidCapture");
    private RigidFeatureCapture() {}
    public static void clear() { batches.clear(); receiverStarts.clear(); flushing = null; capturedParts=0; }
    public static int capturedParts() { return capturedParts; }
    public static long capturedTotal() { return capturedTotal; }
    public static boolean eligible(VertexConsumer builder) {
        var batch=batches.get(builder);
        return FeatureGeometry.worldFrame() && builder instanceof BufferBuilderAccess && batch!=null
                && FeatureGeometry.material(batch.type)!=null;
    }
    public static void track(VertexConsumer builder, RenderType type) {
        if (FeatureGeometry.worldFrame() && type != null) batches.computeIfAbsent(builder, ignored -> new Batch(type));
        trackReceiverOnly(builder);
    }
    public static void trackReceiverOnly(VertexConsumer builder) {
        if (PlayerShadowPolicy.receiverOnly() && batches.containsKey(builder) && builder instanceof BufferBuilderAccess access)
            receiverStarts.putIfAbsent(builder, access.mcvulkanrt$vertices());
    }
    private static void finishReceiverOnly(VertexConsumer builder) {
        var first = receiverStarts.remove(builder);
        var batch = batches.get(builder);
        if (first == null || batch == null) return;
        int end = ((BufferBuilderAccess)builder).mcvulkanrt$vertices();
        if (end > first) batch.spans.add(new Span(first, end, null));
    }
    public static void finishReceiverOnly() {
        while (!receiverStarts.isEmpty()) finishReceiverOnly(receiverStarts.keySet().iterator().next());
    }
    public static Pending begin(VertexConsumer builder, PoseStack.Pose pose, RigidModelMesh mesh, int color) {
        if (PlayerShadowPolicy.receiverOnly()) return null;
        if (!FeatureGeometry.worldFrame() || !(builder instanceof BufferBuilderAccess access)) return null;
        var batch = batches.get(builder);
        if (batch == null) return null; // Wrapped sprite/decal consumers keep the native final-vertex path.
        var material = FeatureGeometry.material(batch.type);
        if (material == null) return null;
        var m = pose.pose();
        // RTXPT accepts TRS, not shear. Non-uniform parent scales can produce shear: keep those final vertices.
        for (int a=0;a<3;a++) for (int b=a+1;b<3;b++) {
            double dot=0, aa=0, bb=0;
            for (int r=0;r<3;r++) { double x=m.get(a,r),y=m.get(b,r); dot+=x*y; aa+=x*x; bb+=y*y; }
            if (aa==0 || bb==0 || Math.abs(dot)>1e-5*Math.sqrt(aa*bb)) return null;
        }
        float[] transform = new float[12];
        for (int r=0;r<3;r++) for (int c=0;c<4;c++) transform[r*4+c]=m.get(c,r);
        transform[3]=(float)(m.m30()+FeatureGeometry.relativeCameraX());
        transform[7]=(float)(m.m31()+FeatureGeometry.relativeCameraY());
        transform[11]=(float)(m.m32()+FeatureGeometry.relativeCameraZ());
        try {
            return new Pending(builder, access.mcvulkanrt$vertices(),
                    new FeatureGeometry.Part(material,mesh.vertices(color),3,new AffineTransform(transform),FeatureIdentity.part(mesh)));
        } catch (IllegalArgumentException unsupported) { return null; }
    }
    public static void end(Pending pending) {
        if (pending == null) return;
        int end=((BufferBuilderAccess)pending.builder).mcvulkanrt$vertices();
        if (end-pending.first != pending.part.vertices().positions().length/3) return;
        if (end==pending.first || !FeatureGeometry.add(pending.part)) return;
        batches.get(pending.builder).spans.add(new Span(pending.first,end,pending.part));capturedParts++;capturedTotal++;
    }
    public static void flushing(VertexConsumer builder) { finishReceiverOnly(builder); flushing = batches.get(builder); }
    public static void flushed(VertexConsumer builder) { batches.remove(builder); flushing = null; }
    static List<Span> spans(int vertexCount) {
        if (flushing==null || flushing.spans.isEmpty()) return List.of();
        int previous=0;
        for (var span:flushing.spans) {
            int primitive = flushing.type.primitiveTopology() == com.mojang.blaze3d.PrimitiveTopology.TRIANGLES ? 3 : 4;
            if (span.first<previous || span.end>vertexCount || span.first%primitive!=0 || span.end%primitive!=0)
                throw new IllegalStateException("Rigid capture spans do not match Minecraft's completed buffer");
            previous=span.end;
        }
        return flushing.spans;
    }
    /** Opt-in acceptance compares the substituted geometry with MC's actual final CPU vertices. */
    static void verify(MeshData mesh,List<Span> spans) {
        if(!VERIFY) return;
        var format=mesh.drawState().format();int stride=format.getVertexSize();
        for(var span:spans) {
            if (span.part == null) continue;
            var actual=FeatureVertices.decode(mesh.vertexBuffer().slice(span.first*stride,(span.end-span.first)*stride),
                    format,mesh.drawState().primitiveTopology(),span.end-span.first,
                    FeatureGeometry.relativeCameraX(),FeatureGeometry.relativeCameraY(),FeatureGeometry.relativeCameraZ());
            var local=span.part.vertices();var t=span.part.transform();
            for(int v=0;v<actual.positions().length/3;v++) {
                for(int r=0;r<3;r++) {
                    double expected=t.element(r*4+3);
                    for(int c=0;c<3;c++) expected+=(double)t.element(r*4+c)*local.positions()[v*3+c];
                    if(Math.abs(expected-actual.positions()[v*3+r])>2e-4)
                        throw new IllegalStateException("Rigid capture differs from Minecraft's final position at vertex "+v);
                }
                if(actual.colors()[v]!=local.colors()[v]) throw new IllegalStateException("Rigid model tint mismatch");
                if(Math.abs(actual.uv()[v*2]-local.uv()[v*2])>1e-6 || Math.abs(actual.uv()[v*2+1]-local.uv()[v*2+1])>1e-6)
                    throw new IllegalStateException("Rigid model UV mismatch");
            }
        }
    }
}
