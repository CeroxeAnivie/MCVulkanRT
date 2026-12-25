package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import top.ceroxe.mcvulkanrt.mixin.BufferBuilderAccess;

/** Frame-local ownership of vanilla submissions and the native buffer spans they actually emit. */
final class FeatureCaptureSources {
    private static final int MAX_NODES=16384;
    private record Scope(Object owner) {}
    private record Start(Object owner,int first) {}
    private static final IdentityHashMap<Object,Object> nodes=new IdentityHashMap<>();
    private static final IdentityHashMap<VertexConsumer,Start> starts=new IdentityHashMap<>();
    private static final IdentityHashMap<VertexConsumer,ArrayList<RetainedFeatureCapture.Span>> batches=new IdentityHashMap<>();
    private static final ArrayDeque<Scope> scopes=new ArrayDeque<>();
    private static Object capturing;
    private static Object submitting;
    private static List<RetainedFeatureCapture.Span> flushing=List.of();

    private FeatureCaptureSources() {}
    static void clear(){nodes.clear();starts.clear();batches.clear();scopes.clear();capturing=null;submitting=null;flushing=List.of();}
    static Object submitting(Object owner){var previous=submitting;submitting=owner;return previous;}
    static void mark(Object node,Object owner){
        if(owner==null)owner=submitting;
        if(FeatureGeometry.worldFrame()&&owner!=null&&nodes.size()<MAX_NODES)nodes.put(node,owner);
    }
    static Object owner(Object node){return nodes.get(node);}
    static void begin(Object node){
        finish();scopes.push(new Scope(capturing));capturing=nodes.get(node);
    }
    static void end(){finish();capturing=scopes.pop().owner();}
    static void track(VertexConsumer builder){
        if(capturing!=null&&builder instanceof BufferBuilderAccess access&&!starts.containsKey(builder))
            starts.put(builder,new Start(capturing,access.mcvulkanrt$vertices()));
    }
    private static void finish(){while(!starts.isEmpty())finish(starts.keySet().iterator().next());}
    private static void finish(VertexConsumer builder){
        var start=starts.remove(builder);if(start==null)return;
        int end=((BufferBuilderAccess)builder).mcvulkanrt$vertices();
        if(end>start.first())batches.computeIfAbsent(builder,key->new ArrayList<>())
                .add(new RetainedFeatureCapture.Span(start.owner(),start.first(),end));
    }
    static void flushing(VertexConsumer builder){
        finish(builder);var spans=batches.get(builder);flushing=spans==null?List.of():spans;
    }
    static List<RetainedFeatureCapture.Span> spans(){return flushing;}
    static void flushed(VertexConsumer builder){starts.remove(builder);batches.remove(builder);flushing=List.of();}
}
