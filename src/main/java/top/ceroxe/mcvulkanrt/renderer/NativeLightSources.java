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
    private record Section(int x,int y,int z) { }
    private record SectionSources(int[] packed,int[] rgb,SparseLightSource[] sources,
            it.unimi.dsi.fastutil.shorts.Short2ObjectOpenHashMap<SparseLightSource> byVertex) {
        boolean matches(ByteBuffer bytes,int offset,int count){
            if(count!=packed.length)return false;
            for(int i=0;i<count;i++)if(bytes.getInt(offset+i*8)!=packed[i]||bytes.getInt(offset+i*8+4)!=rgb[i])return false;
            return true;
        }
    }
    private Map<Section,SectionSources> blockSections=new HashMap<>(),blockSectionScratch=new HashMap<>();
    private long nextBlockId;
    List<SparseLightSource> blocks(ResourceData data){
        if(data==previousBlocks)return blocks;
        var b=bytes(data);var result=new ArrayList<SparseLightSource>(b.getInt(8));
        blockSectionScratch.clear();
        int buckets=b.getInt(4)+1;
        for(int bucket=0;bucket<buckets;bucket++){
            int record=(4+bucket*8)*4,count=b.getInt(record+16);
            if(count==0)continue;
            int offset=b.getInt(record+12)*4;
            int sx=b.getInt(record),sy=b.getInt(record+4),sz=b.getInt(record+8);
            var key=new Section(sx,sy,sz);var section=blockSections.get(key);
            if(section==null||!section.matches(b,offset,count)){
                int[] packed=new int[count],rgb=new int[count];var sources=new SparseLightSource[count];
                var byVertex=new it.unimi.dsi.fastutil.shorts.Short2ObjectOpenHashMap<SparseLightSource>(count);
                for(int i=0;i<count;i++){
                    int value=packed[i]=b.getInt(offset+i*8),color=rgb[i]=b.getInt(offset+i*8+4);
                    short vertex=(short)(value&4095);
                    var old=section==null?null:section.byVertex().get(vertex);
                    float level=value>>>12,red=((color>>>16)&255)/255f,green=((color>>>8)&255)/255f,blue=(color&255)/255f;
                    if(old!=null&&old.range()==level&&old.red()==red&&old.green()==green&&old.blue()==blue)sources[i]=old;
                    else sources[i]=source(old==null?nextBlockId++:old.id(),sx*16+(value&15)+.5,
                            sy*16+((value>>>4)&15)+.5,sz*16+((value>>>8)&15)+.5,.5f,level,red,green,blue,false);
                    byVertex.put(vertex,sources[i]);
                }
                section=new SectionSources(packed,rgb,sources,byVertex);
            }
            blockSectionScratch.put(key,section);Collections.addAll(result,section.sources());
        }
        result.sort(Comparator.comparingLong(SparseLightSource::id));
        var retired=blockSections;blockSections=blockSectionScratch;blockSectionScratch=retired;blockSectionScratch.clear();
        boolean same=result.size()==blocks.size();
        for(int i=0;same&&i<result.size();i++)same=result.get(i)==blocks.get(i);
        if(!same)blocks=List.copyOf(result);
        previousBlocks=data;return blocks;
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
    void reset(){previousBlocks=previousDynamic=null;blocks=dynamic=List.of();blockSections.clear();blockSectionScratch.clear();nextBlockId=0;}
    static SparseLightSource source(long id,double x,double y,double z,float radius,float level,float r,float g,float b,boolean dynamic){
        return new SparseLightSource(id,SparseLightSource.Shape.BOX,x,y,z,radius,radius,radius,0,-1,0,
                r,g,b,level/15f,level,1,1,-1,SparseLightSource.Composition.VISIBLE_GROUP_CHANNEL_MAX,0,true,
                dynamic?SparseLightSource.Layer.DYNAMIC:SparseLightSource.Layer.STATIC,
                SparseLightSource.Attenuation.MANHATTAN_LINEAR,
                dynamic?SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1:SparseLightSource.Visibility.CENTER_BOX_SUPPORT_V1);
    }
}
