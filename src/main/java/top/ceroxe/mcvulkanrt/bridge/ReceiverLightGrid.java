package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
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
        var cells=new Int2ObjectOpenHashMap<IntArrayList>();
        int references=0;
        for(int i=0;i<lights.size();i++){
            var l=lights.get(i);
            double r=l.range();
            for(int z=cell(l.z()-l.halfZ()-r);z<=cell(l.z()+l.halfZ()+r);z++){
                double rz=r-gap(l.z(),z,l.halfZ());
                if(rz<=0)continue;
                for(int y=cell(l.y()-l.halfY()-rz);y<=cell(l.y()+l.halfY()+rz);y++){
                    double ry=rz-gap(l.y(),y,l.halfY());
                    if(ry<=0)continue;
                    for(int x=cell(l.x()-l.halfX()-ry);x<=cell(l.x()+l.halfX()+ry);x++){
                        if(gap(l.x(),x,l.halfX())>=ry)continue;
                        int key=key(x,y,z);
                        var indices=cells.get(key);
                        if(indices==null){indices=new IntArrayList(2);cells.put(key,indices);}
                        indices.add(i);references++;
                    }
                }
            }
        }
        int slots=2;while(slots<cells.size()*2)slots<<=1;
        int first=4+slots*3,base=first+references;
        var data=ByteBuffer.allocateDirect((base+lights.size()*12)*4).order(ByteOrder.nativeOrder());
        data.putInt(slots-1).putInt(base).putInt(lights.size()).putInt(references);
        int cursor=first;
        for(var entry:cells.int2ObjectEntrySet()){
            int key=entry.getIntKey(),slot=hash(key)&(slots-1);
            while(data.getInt(24+12*slot)!=0)slot=(slot+1)&(slots-1);
            int offset=16+slot*12;
            var indices=entry.getValue();
            data.putInt(offset,key).putInt(offset+4,cursor).putInt(offset+8,indices.size());
            for(int j=0;j<indices.size();j++)data.putInt(cursor++*4,base+indices.getInt(j)*12);
        }
        data.position(base*4);
        for(var l:lights){
            data.putFloat(wrapped(l.x())).putFloat(wrapped(l.y())).putFloat(wrapped(l.z())).putFloat(l.range());
            data.putFloat(l.halfX()).putFloat(l.halfY()).putFloat(l.halfZ()).putFloat(l.intensity());
            int flags=field.slot(l)+1;
            if(l.layer()==SparseLightSource.Layer.DYNAMIC)flags|=1<<16;
            if(l.visibility()==SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1)flags|=1<<17;
            data.putFloat(l.red()).putFloat(l.green()).putFloat(l.blue()).putInt(flags);
        }
        return data.flip();
    }
}
