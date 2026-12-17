package top.ceroxe.mcvulkanrt.lighting;

import java.util.*;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import top.ceroxe.mcvulkanrt.mixin.BufferBuilderAccess;

/** Tag native armor submits, then observe their already-animated final vertex spans. */
public final class EquipmentLightCapture {
    public record Source(Entity entity,EquipmentSlot slot) {}
    private record Span(int first,int end,Source source) {}
    private record Pending(int first,Source source) {}
    private static final IdentityHashMap<Object,Source> nodes=new IdentityHashMap<>();
    private static final IdentityHashMap<VertexConsumer,ArrayList<Span>> batches=new IdentityHashMap<>();
    private static final IdentityHashMap<VertexConsumer,Pending> starts=new IdentityHashMap<>();
    private static Source submitting,capturing;
    private static List<Span> flushing=List.of();
    private static Vec3 camera=Vec3.ZERO;
    private EquipmentLightCapture() {}
    public static void begin(Vec3 position){nodes.clear();batches.clear();starts.clear();submitting=capturing=null;flushing=List.of();camera=position;}
    public static Source submit(Entity owner,EquipmentSlot slot,ItemStack item){
        var previous=submitting;submitting=owner!=null&&EmissionMaterials.item(item,owner).level()>0?new Source(owner,slot):null;return previous;
    }
    public static void restoreSubmit(Source value){submitting=value;}
    public static void mark(Object node){if(submitting!=null)nodes.put(node,submitting);}
    public static Source capture(Object node){var previous=capturing;capturing=nodes.get(node);return previous;}
    public static void restoreCapture(Source value){while(!starts.isEmpty())finish(starts.keySet().iterator().next());capturing=value;}
    public static void track(VertexConsumer builder){
        if(capturing!=null&&builder instanceof BufferBuilderAccess access){
            batches.computeIfAbsent(builder,k->new ArrayList<>());starts.putIfAbsent(builder,new Pending(access.mcvulkanrt$vertices(),capturing));
        }
    }
    private static void finish(VertexConsumer builder){
        var pending=starts.remove(builder);if(pending==null)return;
        int end=((BufferBuilderAccess)builder).mcvulkanrt$vertices();
        if(end>pending.first)batches.get(builder).add(new Span(pending.first,end,pending.source));
    }
    public static void flushing(VertexConsumer builder){finish(builder);flushing=batches.getOrDefault(builder,new ArrayList<>());}
    public static void flushed(VertexConsumer builder){batches.remove(builder);flushing=List.of();}
    public static void vertices(MeshData mesh){
        if(flushing.isEmpty())return;
        var position=mesh.drawState().format().getElement("Position");if(position==null)return;
        int stride=mesh.drawState().format().getVertexSize();var data=mesh.vertexBuffer().duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for(var span:flushing){
            double minX=Double.POSITIVE_INFINITY,minY=minX,minZ=minX,maxX=Double.NEGATIVE_INFINITY,maxY=maxX,maxZ=maxX;
            for(int v=span.first;v<span.end;v++){
                int offset=v*stride+position.offset();float x=data.getFloat(offset),y=data.getFloat(offset+4),z=data.getFloat(offset+8);
                minX=Math.min(minX,x);minY=Math.min(minY,y);minZ=Math.min(minZ,z);maxX=Math.max(maxX,x);maxY=Math.max(maxY,y);maxZ=Math.max(maxZ,z);
            }
            HeldItemLights.capturePosition(span.source.entity,span.source.slot,camera.add((minX+maxX)*.5,(minY+maxY)*.5,(minZ+maxZ)*.5),
                    HeldItemLights.support(maxX-minX,maxY-minY,maxZ-minZ),false);
        }
    }
}
