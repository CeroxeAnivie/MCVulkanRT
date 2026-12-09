package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import top.ceroxe.rt.renderer.api.*;
import top.ceroxe.mcvulkanrt.lighting.DynamicLightBuffer;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex;

/** Translate the existing exact light snapshots only when their immutable identity changes. */
final class NativeLightSources {
    // Leave 1/64 of a block between the self-shadow guard and the nearest adjacent
    // face, so the ray-end bias cannot cut off that face even on a face-normal ray.
    private static final float TORCH_VISIBILITY_RADIUS=.5f-1f/64f;
    // The stock torch's emitting cap is two model texels across (x/z = 7..9).
    private static final float TORCH_EMITTER_RADIUS=1f/16f;
    private ResourceData previousBlocks,previousDynamic;
    private List<SparseLightSource> blocks=List.of(),dynamic=List.of();
    private record Section(int x,int y,int z) { }
    private record SectionSources(int[] packed,int[] rgb,SparseLightSource[] sources,
            it.unimi.dsi.fastutil.shorts.Short2ObjectOpenHashMap<SparseLightSource> byVertex,
            long minId,long maxId) {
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
        var b=bytes(data);
        var bucketOrder=new ArrayList<SectionSources>(b.getInt(12));
        long minId=Long.MAX_VALUE,maxId=-1;
        int live=0;
        boolean changed=false;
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
                    // A torch doesn't occupy the corners of its cell. Trace through them, but
                    // keep the original attenuation box and the self-shadow guard at the torch.
                    boolean torch=(color&BlockLightIndex.TORCH_SUPPORT)!=0;
                    var visibility=torch?SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1:SparseLightSource.Visibility.CENTER_BOX_SUPPORT_V1;
                    if(old!=null&&old.visibility()==visibility&&old.range()==level&&old.red()==red&&old.green()==green&&old.blue()==blue)sources[i]=old;
                    else sources[i]=source(old==null?nextBlockId++:old.id(),sx*16+(value&15)+.5,
                            sy*16+((value>>>4)&15)+.5,sz*16+((value>>>8)&15)+.5,.5f,level,red,green,blue,false,visibility,
                            torch?TORCH_VISIBILITY_RADIUS:-1,torch?TORCH_EMITTER_RADIUS:-1);
                    byVertex.put(vertex,sources[i]);
                }
                var emitted=patches(packed,rgb,sources);
                long first=Long.MAX_VALUE,last=-1;
                for(var light:emitted){first=Math.min(first,light.id());last=Math.max(last,light.id());}
                section=new SectionSources(packed,rgb,emitted,byVertex,first,last);
                changed=true;
            }
            blockSectionScratch.put(key,section);
            bucketOrder.add(section);
            live+=section.sources.length;
            minId=Math.min(minId,section.minId);maxId=Math.max(maxId,section.maxId);
        }
        if(changed||blockSectionScratch.size()!=blockSections.size())
            blocks=orderedBlocks(bucketOrder,live,minId,maxId);
        var retired=blockSections;blockSections=blockSectionScratch;blockSectionScratch=retired;blockSectionScratch.clear();
        previousBlocks=data;return blocks;
    }

    private List<SparseLightSource> orderedBlocks(List<SectionSources> sections,int live,long minId,long maxId){
        if(live==0)return List.of();
        // IDs are unique across live block positions. A merged lava box keeps just its anchor ID.
        // Limit scatter storage to two slots per emitted light even after a long flight or a large merge.
        long span=maxId-minId+1;
        SparseLightSource[] ordered;
        if(span>0 && span<=2L*live && span<=Integer.MAX_VALUE){
            ordered=new SparseLightSource[(int)span];
            for(var section:sections)for(var light:section.sources)ordered[(int)(light.id()-minId)]=light;
            if(span!=live){
                int out=0;
                for(var light:ordered)if(light!=null)ordered[out++]=light;
            }
        }else{
            ordered=new SparseLightSource[live];
            int out=0;
            for(var section:sections){
                System.arraycopy(section.sources,0,ordered,out,section.sources.length);
                out+=section.sources.length;
            }
            Arrays.sort(ordered,Comparator.comparingLong(SparseLightSource::id));
        }
        boolean same=live==blocks.size();
        for(int i=0;same&&i<live;i++)same=ordered[i]==blocks.get(i);
        if(same)return blocks;
        return List.of(ordered.length==live?ordered:Arrays.copyOf(ordered,live));
    }
    // Merge only filled, same-height rectangles of lava blocks. L1 attenuation to the union
    // of touching boxes equals their maximum unoccluded field. Limit the shadow footprint
    // to four blocks per side so a single occluder cannot shadow an entire lake.
    private static SparseLightSource[] patches(int[] packed,int[] rgb,SparseLightSource[] sources){
        int[] slots=null;
        for(int i=0;i<rgb.length;i++)if((rgb[i]&top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.LAVA_PATCH)!=0){
            if(slots==null)slots=new int[4096]; slots[packed[i]&4095]=i+1;
        }
        if(slots==null)return sources;
        var out=new ArrayList<SparseLightSource>();
        for(int i=0;i<sources.length;i++)if((rgb[i]&top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.LAVA_PATCH)==0)out.add(sources[i]);
        for(int cell=0;cell<slots.length;cell++)if(slots[cell]!=0){
            int i=slots[cell]-1,w=1,d=1;
            while(w<4&&(cell&15)+w<16&&same(slots[cell+w],i,packed,rgb))w++;
            depth:while(d<4&&(cell>>>8)+d<16){for(int x=0;x<w;x++)if(!same(slots[cell+256*d+x],i,packed,rgb))break depth; d++;}
            for(int z=0;z<d;z++)Arrays.fill(slots,cell+256*z,cell+256*z+w,0);
            var q=sources[i];out.add(w==1&&d==1?q:new SparseLightSource(q.id(),q.shape(),q.x()+(w-1)*.5,q.y(),q.z()+(d-1)*.5,w*.5f,.5f,d*.5f,0,-1,0,q.red(),q.green(),q.blue(),q.intensity(),q.range(),1,1,-1,q.composition(),q.group(),true,q.layer(),q.attenuation(),q.visibility(),q.visibilityRadius(),q.emitterRadius()));
        }
        return out.toArray(SparseLightSource[]::new);
    }
    private static boolean same(int slot,int i,int[] packed,int[] rgb){return slot!=0&&rgb[slot-1]==rgb[i]&&(packed[slot-1]>>>12)==(packed[i]>>>12);}
    List<SparseLightSource> dynamic(ResourceData data){
        if(data==previousDynamic)return dynamic;
        var b=bytes(data);var result=new ArrayList<SparseLightSource>();int buckets=b.getInt(4)+1;
        for(int bucket=0;bucket<buckets;bucket++){
            int record=(DynamicLightBuffer.HEADER_WORDS+bucket*8)*4,count=b.getInt(record+16),offset=b.getInt(record+12)*4;
            int sx=b.getInt(record),sy=b.getInt(record+4),sz=b.getInt(record+8);
            for(int i=0;i<count;i++){
                int p=offset+i*DynamicLightBuffer.STRIDE*4;
                result.add(source(DynamicLightBuffer.sourceId(b,p),sx*16.0+b.getFloat(p),sy*16.0+b.getFloat(p+4),
                        sz*16.0+b.getFloat(p+8),b.getFloat(p+28),b.getFloat(p+12),
                        b.getFloat(p+16),b.getFloat(p+20),b.getFloat(p+24),true));
            }
        }
        dynamic=List.copyOf(result);previousDynamic=data;return dynamic;
    }
    private static ByteBuffer bytes(ResourceData data){return data.bytes().order(ByteOrder.LITTLE_ENDIAN);}
    void reset(){previousBlocks=previousDynamic=null;blocks=dynamic=List.of();blockSections.clear();blockSectionScratch.clear();nextBlockId=0;}
    static SparseLightSource source(long id,double x,double y,double z,float radius,float level,float r,float g,float b,boolean dynamic){
        return source(id,x,y,z,radius,level,r,g,b,dynamic,dynamic?SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1:SparseLightSource.Visibility.CENTER_BOX_SUPPORT_V1,-1,-1);
    }
    private static SparseLightSource source(long id,double x,double y,double z,float radius,float level,float r,float g,float b,boolean dynamic,SparseLightSource.Visibility visibility,float visibilityRadius,float emitterRadius){
        return new SparseLightSource(id,SparseLightSource.Shape.BOX,x,y,z,radius,radius,radius,0,-1,0,
                r,g,b,level/15f,level,1,1,-1,SparseLightSource.Composition.VISIBLE_GROUP_CHANNEL_MAX,0,true,
                dynamic?SparseLightSource.Layer.DYNAMIC:SparseLightSource.Layer.STATIC,
                SparseLightSource.Attenuation.MANHATTAN_LINEAR,
                visibility,visibilityRadius,emitterRadius);
    }
}
