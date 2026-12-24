package top.ceroxe.mcvulkanrt.bridge;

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
    private final int[] touched=new int[MAX];
    private int texture,capacity,stamp;
    private List<SparseLightSource> indexed=List.of();
    int texture(){return texture;}
    private int filter;
    int filter(){return filter;}
    int slot(SparseLightSource light){return slots.getOrDefault(light,-1);}
    List<SparseLightSource> lights(){return indexed;}
    int layers(){return allocated.length();}
    boolean reaches(int x,int y,int z){
        for(int p=allocated.nextSetBit(0);p>=0;p=allocated.nextSetBit(p+1))if(intersects(owners[p],x,y,z))return true;
        return false;
    }
    void invalidate(){dirty.or(allocated);}
    void update(CameraFrame camera,FeatureShadowMask features){
        current.clear();stamp++;
        if(features!=null && features.lights()!=null){
            var frustum=new CasterFrustum(camera);
            for(var l:features.lights())if(frustum.reachesView(l))current.add(l);
            if(features.movingLights()!=null)for(var l:features.movingLights())if(frustum.reachesView(l))current.add(l);
        }
        if(current.size()>MAX){
            // Prefer the nearest support volumes in exceptionally dense scenes.
            current.sort(java.util.Comparator.comparingDouble(l->Math.abs(l.x()-camera.x())+Math.abs(l.y()-camera.y())+Math.abs(l.z()-camera.z())-l.range()));
        }
        boolean changed=!indexed.equals(current);
        if(changed){
            int count=Math.min(MAX,current.size());
            for(int i=0;i<count;i++){
                int page=slot(current.get(i));if(page>=0)touched[page]=stamp;
            }
            for(int i=allocated.nextSetBit(0);i>=0;i=allocated.nextSetBit(i+1))if(touched[i]!=stamp){
                slots.remove(owners[i]);owners[i]=null;allocated.clear(i);dirty.clear(i);
            }
            for(int i=0;i<count;i++){
                var l=current.get(i);if(slots.containsKey(l))continue;
                int page=allocated.nextClearBit(0);allocated.set(page);owners[page]=l;slots.put(l,page);dirty.set(page);
            }
            indexed=List.copyOf(current);
        }
        if(texture==0||capacity<allocated.length()){
            capacity=Math.min(MAX,Math.max(16,Integer.highestOneBit(Math.max(1,allocated.length()-1))*2));
            if(texture!=0)glDeleteTextures(texture);
            if(filter!=0)glDeleteTextures(filter);
            filter=DirectionalCasterField.transmission(3*SIZE,2*SIZE,capacity);
            texture=glCreateTextures(GL_TEXTURE_2D_ARRAY);
            glTextureStorage3D(texture,1,GL_DEPTH_COMPONENT16,3*SIZE,2*SIZE,capacity);
            glTextureParameteri(texture,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glTextureParameteri(texture,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            invalidate();
        }
    }
    static boolean intersects(SparseLightSource l,int x,int y,int z){
        double dx=Math.max(0,Math.abs(l.x()-x-8)-9-l.halfX());
        double dy=Math.max(0,Math.abs(l.y()-y-8)-9-l.halfY());
        double dz=Math.max(0,Math.abs(l.z()-z-8)-9-l.halfZ());
        return dx+dy+dz<=l.range()+.1;
    }
    void changed(int x,int y,int z){
        for(int p=allocated.nextSetBit(0);p>=0;p=allocated.nextSetBit(p+1))
            if(!dirty.get(p)&&intersects(owners[p],x,y,z))dirty.set(p);
    }
    void rasterize(DirectionalCasterField field){
        for(int p=dirty.nextSetBit(0);p>=0;p=dirty.nextSetBit(p+1)){
            field.drawLocal(texture,p,owners[p]);dirty.clear(p);
        }
    }
    @Override public void close(){
        if(filter!=0)glDeleteTextures(filter);filter=0;
        if(texture!=0)glDeleteTextures(texture);texture=capacity=0;
        slots.clear();allocated.clear();dirty.clear();Arrays.fill(owners,null);indexed=List.of();current.clear();
    }
}
