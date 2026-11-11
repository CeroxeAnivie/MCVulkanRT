package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;

/** Translate the existing exact light snapshots only when their immutable identity changes. */
final class NativeLightSources {
    private ResourceData previousBlocks,previousDynamic;
    private List<SparseLightSource> blocks=List.of(),dynamic=List.of();
    private record Position(int x,int y,int z) { }
    private Map<Position,Long> blockIds=new HashMap<>(),blockIdScratch=new HashMap<>();
    private long nextBlockId;
    List<SparseLightSource> blocks(ResourceData data){
        if(data==previousBlocks)return blocks;
        var b=bytes(data);var result=new ArrayList<SparseLightSource>();
        blockIdScratch.clear();
        int buckets=b.getInt(4)+1;
        for(int bucket=0;bucket<buckets;bucket++){
            int record=(4+bucket*8)*4,count=b.getInt(record+16),offset=b.getInt(record+12)*4;
            int sx=b.getInt(record),sy=b.getInt(record+4),sz=b.getInt(record+8);
            for(int i=0;i<count;i++){
                int packed=b.getInt(offset+i*8),rgb=b.getInt(offset+i*8+4);
                int x=sx*16+(packed&15),y=sy*16+((packed>>>4)&15),z=sz*16+((packed>>>8)&15);
                var position=new Position(x,y,z);
                Long retained=blockIds.get(position);
                long id=retained!=null?retained:nextBlockId++;
                blockIdScratch.put(position,id);
                result.add(source(id,x+.5,y+.5,z+.5,.5f,packed>>>12,
                        ((rgb>>>16)&255)/255f,((rgb>>>8)&255)/255f,(rgb&255)/255f,false));
            }
        }
        result.sort(Comparator.comparingLong(SparseLightSource::id));
        var retired=blockIds;blockIds=blockIdScratch;blockIdScratch=retired;blockIdScratch.clear();
        blocks=List.copyOf(result);previousBlocks=data;return blocks;
    }
    List<SparseLightSource> dynamic(ResourceData data){
        if(data==previousDynamic)return dynamic;
        var b=bytes(data);var result=new ArrayList<SparseLightSource>();int buckets=b.getInt(4)+1;
        for(int bucket=0;bucket<buckets;bucket++){
            int record=(DynamicLightBuffer.HEADER_WORDS+bucket*8)*4,count=b.getInt(record+16),offset=b.getInt(record+12)*4;
            int sx=b.getInt(record),sy=b.getInt(record+4),sz=b.getInt(record+8);
            for(int i=0;i<count;i++){
                int p=offset+i*DynamicLightBuffer.STRIDE*4;
                result.add(source((1L<<62)+result.size(),sx*16.0+b.getFloat(p),sy*16.0+b.getFloat(p+4),
                        sz*16.0+b.getFloat(p+8),b.getFloat(p+28),b.getFloat(p+12),
                        b.getFloat(p+16),b.getFloat(p+20),b.getFloat(p+24),true));
            }
        }
        dynamic=List.copyOf(result);previousDynamic=data;return dynamic;
    }
    private static ByteBuffer bytes(ResourceData data){return data.bytes().order(ByteOrder.LITTLE_ENDIAN);}
    void reset(){previousBlocks=previousDynamic=null;blocks=dynamic=List.of();blockIds.clear();blockIdScratch.clear();nextBlockId=0;}
    static SparseLightSource source(long id,double x,double y,double z,float radius,float level,float r,float g,float b,boolean dynamic){
        return new SparseLightSource(id,SparseLightSource.Shape.BOX,x,y,z,radius,radius,radius,0,-1,0,
                r,g,b,level/15f,level,1,1,-1,SparseLightSource.Composition.VISIBLE_GROUP_CHANNEL_MAX,0,true,
                dynamic?SparseLightSource.Layer.DYNAMIC:SparseLightSource.Layer.STATIC,
                SparseLightSource.Attenuation.MANHATTAN_LINEAR,
                dynamic?SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1:SparseLightSource.Visibility.CENTER_BOX_SUPPORT_V1);
    }
}
