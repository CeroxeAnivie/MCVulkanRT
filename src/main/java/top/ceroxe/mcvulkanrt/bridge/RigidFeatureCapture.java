package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.MeshData;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.renderer.rendertype.RenderType;
import top.ceroxe.mcvulkanrt.mixin.BufferBuilderAccess;

/** Mark receiver-only spans in MC's final buffer; no replacement model or second animation. */
public final class RigidFeatureCapture {
    public record Span(int first,int end,boolean copied) {}
    private record Pending(VertexConsumer builder,int first) {}
    private static final IdentityHashMap<VertexConsumer,ArrayList<Span>> batches=new IdentityHashMap<>();
    private static final java.util.ArrayDeque<Pending> pending=new java.util.ArrayDeque<>();
    private static VertexConsumer current;
    private static List<Span> flushing=List.of();
    private RigidFeatureCapture() {}
    public static void clear() {batches.clear();pending.clear();current=null;flushing=List.of();FeatureCaptureSources.clear();}
    public static void track(VertexConsumer builder,RenderType type) {
        current=builder;
        if(FeatureGeometry.worldFrame() && type!=null) batches.computeIfAbsent(builder,k->new ArrayList<>());
        FeatureCaptureSources.track(builder);
    }
    public static void trackReceiverOnly(VertexConsumer builder) {
        FeatureCaptureSources.track(builder instanceof BufferBuilderAccess?builder:current);
    }
    public static boolean canCapture(){return current instanceof BufferBuilderAccess&&batches.containsKey(current);}
    public static void beginRigid(){pending.push(new Pending(current,((BufferBuilderAccess)current).mcvulkanrt$vertices()));}
    public static void endRigid(){
        var span=pending.pop();int end=((BufferBuilderAccess)span.builder).mcvulkanrt$vertices();
        if(end<=span.first)return;
        var batch=batches.get(span.builder);
        if(!batch.isEmpty()&&batch.getLast().end()==span.first){var old=batch.removeLast();batch.add(new Span(old.first(),end,true));}
        else batch.add(new Span(span.first,end,true));
    }
    public static void finishReceiverOnly() {}
    public static void flushing(VertexConsumer builder) {FeatureCaptureSources.flushing(builder);flushing=batches.get(builder);if(flushing==null)flushing=List.of();}
    public static void flushed(VertexConsumer builder) {FeatureCaptureSources.flushed(builder);batches.remove(builder);flushing=List.of();if(current==builder)current=null;}
    static List<Span> spans(int count) {
        int previous=0;
        for(var span:flushing) {
            if(span.first()<previous || span.end()>count)throw new IllegalStateException("Invalid native receiver span");
            previous=span.end();
        }
        return flushing;
    }
    static void verify(MeshData mesh,List<Span> spans) {}
}
