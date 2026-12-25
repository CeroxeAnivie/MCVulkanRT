package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Arrays;
import top.ceroxe.rt.renderer.api.SparseLightSource;

/** Spatial index over the actual BOX lights published to this lighting frame.
 * Only rebuild when that immutable list changes. Store source attributes once;
 * a cell contains indices for every light whose L1 support intersects it. */
final class ReceiverLightGrid {
    private static final int SIDE=8;
    private static int cell(double v){return (int)Math.floor(v/SIDE);}
    private static double gap(double v,int cell,float extent){
        return Math.max(0,Math.abs(v-(cell*SIDE+SIDE*.5))-extent-SIDE*.5);
    }
    static int key(int x,int y,int z){return (x&1023)|((y&1023)<<10)|((z&1023)<<20);}
    static int hash(int key){int h=key*0x9e3779b9;return h^(h>>>16);}
    private static float wrapped(double p){return (float)(p-Math.floor(p/8192.)*8192.);}

    static ByteBuffer pack(List<SparseLightSource> lights,LocalCasterField field){
        return new ReceiverLightGrid().update(lights,field);
    }
    // A page can change owner even if the camera never moves. Cache only the
    // exact support of its immutable source, not visibility or the packed index.
    private static final class Support {
        SparseLightSource source;
        final IntArrayList keys=new IntArrayList();
        void set(SparseLightSource l){
            if(l.equals(source))return;
            keys.clear();
            double r=l.range();
            for(int z=cell(l.z()-l.halfZ()-r);z<=cell(l.z()+l.halfZ()+r);z++){
                double rz=r-gap(l.z(),z,l.halfZ());
                if(rz<=0)continue;
                for(int y=cell(l.y()-l.halfY()-rz);y<=cell(l.y()+l.halfY()+rz);y++){
                    double ry=rz-gap(l.y(),y,l.halfY());
                    if(ry<=0)continue;
                    for(int x=cell(l.x()-l.halfX()-ry);x<=cell(l.x()+l.halfX()+ry);x++){
                        if(gap(l.x(),x,l.halfX())>=ry)continue;
                        keys.add(key(x,y,z));
                    }
                }
            }
            source=l;
        }
    }
    private Support[] supports=new Support[0];
    private int[] keys=new int[256],counts=new int[256],cursor=new int[256];
    private int[] pages=new int[0];
    private ByteBuffer storage;
    private int lookup(int key){
        int mask=keys.length-1,slot=hash(key)&mask;
        while(counts[slot]!=0&&keys[slot]!=key)slot=(slot+1)&mask;
        return slot;
    }
    private void grow(){
        int[] old=keys,n=counts;
        keys=new int[old.length*2];counts=new int[keys.length];cursor=new int[keys.length];
        for(int i=0;i<n.length;i++)if(n[i]!=0){
            int slot=lookup(old[i]);keys[slot]=old[i];counts[slot]=n[i];
        }
    }
    // Returned memory is borrowed until the next upload on this render thread.
    ByteBuffer update(List<SparseLightSource> lights,LocalCasterField field){
        if(field.layers()>supports.length)supports=Arrays.copyOf(supports,field.layers());
        if(lights.size()>pages.length)pages=new int[lights.size()];
        Arrays.fill(counts,0);
        int references=0,cells=0;
        for(int i=0;i<lights.size();i++){
            var l=lights.get(i);int page=pages[i]=field.slot(l);
            // availableLight ignores a negative layer before updating either
            // coverage or maximum. Preserve the source table but omit those links.
            if(page<0)continue;
            var support=supports[page];
            if(support==null)support=supports[page]=new Support();
            support.set(l);
            var indices=support.keys;references+=indices.size();
            for(int j=0;j<indices.size();j++){
                int k=indices.getInt(j),slot=lookup(k);
                if(counts[slot]++==0){keys[slot]=k;if(++cells*2>keys.length)grow();}
            }
        }
        int slots=keys.length,first=4+slots*3,base=first+references;
        int bytes=(base+lights.size()*12)*4;
        if(storage==null||storage.capacity()<bytes)
            storage=ByteBuffer.allocateDirect(bytes+bytes/2).order(ByteOrder.nativeOrder());
        var data=storage.clear();data.limit(bytes);
        data.putInt(slots-1).putInt(base).putInt(lights.size()).putInt(references);
        int start=first;
        for(int i=0;i<slots;i++){
            cursor[i]=start;
            data.putInt(keys[i]).putInt(start).putInt(counts[i]);start+=counts[i];
        }
        for(int i=0;i<lights.size();i++)if(pages[i]>=0){
            var indices=supports[pages[i]].keys;
            for(int j=0;j<indices.size();j++)data.putInt(cursor[lookup(indices.getInt(j))]++*4,base+i*12);
        }
        data.position(base*4);
        for(int i=0;i<lights.size();i++){
            var l=lights.get(i);
            data.putFloat(wrapped(l.x())).putFloat(wrapped(l.y())).putFloat(wrapped(l.z())).putFloat(l.range());
            data.putFloat(l.halfX()).putFloat(l.halfY()).putFloat(l.halfZ()).putFloat(l.intensity());
            int flags=pages[i]+1;
            if(l.layer()==SparseLightSource.Layer.DYNAMIC)flags|=1<<16;
            if(l.visibility()==SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1)flags|=1<<17;
            data.putFloat(l.red()).putFloat(l.green()).putFloat(l.blue()).putInt(flags);
        }
        return data.flip();
    }
}
