package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import top.ceroxe.mcvulkanrt.renderer.CasterFrustum;
import top.ceroxe.rt.renderer.api.SparseLightSource;
import static org.lwjgl.opengl.GL45C.*;

/** Persistent point-light projections. A slot is a 3x2 array of faces, not
 * six screen samples. A light outside the view still owns all six faces if
 * its attenuation volume intersects the frustum. */
final class LocalCasterField implements AutoCloseable {
    static final int UNIT=13, SIZE=128;
    private static final int MAX=1024;
    private final HashMap<SparseLightSource,Integer> slots=new HashMap<>();
    private final BitSet allocated=new BitSet(MAX),dirty=new BitSet(MAX);
    private final ArrayList<SparseLightSource> current=new ArrayList<>();
    private final SparseLightSource[] owners=new SparseLightSource[MAX];
    private final int[] activePages=new int[MAX];
    private int activeCount;
    private final Long2ObjectOpenHashMap<IntArrayList> support=new Long2ObjectOpenHashMap<>();
    private final ArrayList<IntArrayList> buckets=new ArrayList<>();
    private boolean exhaustive;
    private final int[] touched=new int[MAX];
    private int texture,capacity,stamp,faceSize;
    int faceSize(){return faceSize;}
    private List<SparseLightSource> indexed=List.of();
    int texture(){return texture;}
    private int filter;
    int filter(){return filter;}
    int slot(SparseLightSource light){return slots.getOrDefault(light,-1);}
    List<SparseLightSource> lights(){return indexed;}
    // The receiver list can contain duplicates and records beyond the page
    // budget. Casters operate on the actual owners, never that logical list.
    int activeCount(){return activeCount;}
    int pageAt(int index){return activePages[index];}
    SparseLightSource owner(int page){return owners[page];}
    int layers(){return allocated.length();}
    // Bucket contents belong to the current page assignment, never to a GPU
    // buffer. Only section-aligned lookups may use the spatial fast path.
    IntArrayList pages(int x,int y,int z){
        long key=SectionPos.asLong(x>>4,y>>4,z>>4);
        if(!exhaustive)return support.get(key);
        IntArrayList result=null;
        for(int i=0;i<activeCount;i++){
            int page=activePages[i];
            if(intersects(owners[page],x,y,z)){
                if(result==null)result=new IntArrayList();
                result.add(page);
            }
        }
        return result;
    }
    private static int section(double center,double margin){return (int)Math.floor((center-8+margin)/16);}
    private void indexSupport(){
        support.clear();exhaustive=false;
        int used=0;
        for(int i=0;i<activeCount;i++){
            int page=activePages[i];var light=owners[page];
            double r=light.range()+9.1,rx=r+light.halfX(),ry=r+light.halfY(),rz=r+light.halfZ();
            // Unusually large custom sources must not turn the index into a
            // volume-sized allocation. Keep the exact scan for such scenes.
            if(Math.max(rx,Math.max(ry,rz))>64){exhaustive=true;support.clear();return;}
            int x0=section(light.x(),-rx),x1=section(light.x(),rx);
            int y0=section(light.y(),-ry),y1=section(light.y(),ry);
            int z0=section(light.z(),-rz),z1=section(light.z(),rz);
            for(int x=x0;x<=x1;x++)for(int y=y0;y<=y1;y++)for(int z=z0;z<=z1;z++){
                if(!intersects(light,x<<4,y<<4,z<<4))continue;
                long key=SectionPos.asLong(x,y,z);
                var list=support.get(key);
                if(list==null){
                    if(used==buckets.size())buckets.add(new IntArrayList(4));
                    list=buckets.get(used++);list.clear();support.put(key,list);
                }
                list.add(page);
            }
        }
    }
    boolean reaches(int x,int y,int z){
        return pages(x,y,z)!=null;
    }
    void invalidate(){dirty.or(allocated);}
    void update(CameraFrame camera,FeatureShadowMask features){
        update(camera,features,SIZE);
    }
    void update(CameraFrame camera,FeatureShadowMask features,int edge){
        current.clear();
        if(features!=null && features.lights()!=null){
            var frustum=new CasterFrustum(camera);
            for(var l:features.lights())if(frustum.reachesView(l))current.add(l);
            if(features.movingLights()!=null)for(var l:features.movingLights())if(frustum.reachesView(l))current.add(l);
        }
        if(current.size()>MAX){
            // Prefer the nearest support volumes in exceptionally dense scenes.
            current.sort(java.util.Comparator.comparingDouble(l->Math.abs(l.x()-camera.x())+Math.abs(l.y()-camera.y())+Math.abs(l.z()-camera.z())-l.range()));
        }
        indexLights(current);
        if(texture==0||capacity<allocated.length()||edge!=faceSize){
            faceSize=edge;
            capacity=Math.min(MAX,Math.max(16,Integer.highestOneBit(Math.max(1,allocated.length()-1))*2));
            if(texture!=0)glDeleteTextures(texture);
            if(filter!=0)glDeleteTextures(filter);
            filter=DirectionalCasterField.transmission(3*edge,2*edge,capacity);
            texture=glCreateTextures(GL_TEXTURE_2D_ARRAY);
            glTextureStorage3D(texture,1,GL_DEPTH_COMPONENT16,3*edge,2*edge,capacity);
            glTextureParameteri(texture,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glTextureParameteri(texture,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            invalidate();
        }
    }
    void indexLights(List<SparseLightSource> visible){
        if(indexed.equals(visible))return;
        stamp++;
        int count=Math.min(MAX,visible.size());
        for(int i=0;i<count;i++){
            int page=slot(visible.get(i));if(page>=0)touched[page]=stamp;
        }
        for(int i=allocated.nextSetBit(0);i>=0;i=allocated.nextSetBit(i+1))if(touched[i]!=stamp){
            slots.remove(owners[i]);owners[i]=null;allocated.clear(i);dirty.clear(i);
        }
        for(int i=0;i<count;i++){
            var l=visible.get(i);if(slots.containsKey(l))continue;
            int page=allocated.nextClearBit(0);allocated.set(page);owners[page]=l;slots.put(l,page);dirty.set(page);
        }
        // Walk the bit set only when ownership changes, not per part, face or section.
        activeCount=0;
        for(int page=allocated.nextSetBit(0);page>=0;page=allocated.nextSetBit(page+1))
            activePages[activeCount++]=page;
        indexSupport();
        indexed=List.copyOf(visible);
    }
    static boolean intersects(SparseLightSource l,int x,int y,int z){
        double dx=Math.max(0,Math.abs(l.x()-x-8)-9-l.halfX());
        double dy=Math.max(0,Math.abs(l.y()-y-8)-9-l.halfY());
        double dz=Math.max(0,Math.abs(l.z()-z-8)-9-l.halfZ());
        return dx+dy+dz<=l.range()+.1;
    }
    void changed(int x,int y,int z){
        var candidates=pages(x,y,z);
        if(candidates!=null)for(int i=0;i<candidates.size();i++)dirty.set(candidates.getInt(i));
    }
    void rasterize(DirectionalCasterField field){
        if(!dirty.isEmpty())field.indexLocalDraws(dirty);
        for(int p=dirty.nextSetBit(0);p>=0;p=dirty.nextSetBit(p+1)){
            field.drawLocal(texture,p,owners[p]);dirty.clear(p);
        }
    }
    @Override public void close(){
        if(filter!=0)glDeleteTextures(filter);filter=0;
        if(texture!=0)glDeleteTextures(texture);texture=capacity=0;
        support.clear();buckets.clear();exhaustive=false;
        slots.clear();allocated.clear();activeCount=0;dirty.clear();Arrays.fill(owners,null);indexed=List.of();current.clear();
    }
}
