package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import static org.lwjgl.opengl.GL45C.*;

/** Ranges of native BLOCK quads. No handle or mesh bytes are retained here. */
final class MovingCutouts {
    record Run(int start,int end,boolean animated,boolean stalk,double[] bounds) {}
    final ArrayList<Run> runs=new ArrayList<>();
    boolean separated,moving;
    static MovingCutouts split(Object mesh,int count,int x,int y,int z,CasterAnimation animation){
        if(!(mesh instanceof CompiledTerrain compiled))return null;
        var terrain=compiled.mcvulkanrt$mesh(ChunkSectionLayer.CUTOUT);
        var finder=BlockAtlas.spriteFinder();
        if(finder==null||terrain==null||!terrain.hasAtlasCenters()||terrain.indexCount()!=count)return null;
        var result=new MovingCutouts();
        var clocks=new java.util.HashSet<SpriteAnimation>();
        var p=terrain.shadowPositions();
        int start=0,kind=0;
        double[] box=null;
        for(int i=0;i<=count/6;i++){
            int next=-1;
            if(i<count/6){
                var sprite=finder.find(terrain.atlasCenterU(i),terrain.atlasCenterV(i));
                if(sprite==null)return null;
                var s=sprite.contents();
                var clock=((SpritePixels)s).mcvulkanrt$animation();
                if(animation.moving(clock)){next=1;clocks.add(clock);}
                else next=DrySurfaceAtlas.stalk(s.name().getPath())?2:0;
            }
            if(next!=kind){
                if(i>start)result.runs.add(new Run(start,i,kind==1,kind==2,box));
                start=i;kind=next;
                if(kind>0)result.moving=true;
                box=kind<=0?null:new double[]{x+32,y+32,z+32,x-16,y-16,z-16};
            }
            if(box!=null)for(int v=12*i;v<12*i+12;v+=3)for(int k=0;k<3;k++){
                double a=(k==0?x:k==1?y:z)+(double)p.get(v+k);
                box[k]=Math.min(box[k],a-.125);box[k+3]=Math.max(box[k+3],a+.125);
            }
        }
        result.separated=!clocks.isEmpty()&&animation.coveredBy(clocks);
        return result;
    }
    // A light-space tile is backed up once, even if many animated quads
    // overlap it. Only these depth texels can need restoration next frame.
    static final class Backing implements AutoCloseable {
        private static final int TILE=128,ROW=64;
        private final java.util.BitSet dirty=new java.util.BitSet(ROW*ROW);
        private final IntArrayList saved=new IntArrayList();
        private int texture,height;
        boolean mark(Run run,DirectionalCasterField.Page page,int side,float density,int ox,int oy,int oz){
            double[] b=run.bounds();double x=(b[0]+b[3])*.5-ox,y=(b[1]+b[4])*.5-oy;
            double u=side*.5+(x*page.sy-y*page.sx+page.phase)*density;
            double r=(Math.abs(page.sy)*(b[3]-b[0])+Math.abs(page.sx)*(b[4]-b[1]))*.5*density+1;
            double bottom=side*.5+(b[2]-oz)*density-1,top=side*.5+(b[5]-oz)*density+1;
            if(u+r<page.left||u-r>=page.right||top<page.bottom||bottom>=page.top)return false;
            int low=Math.max(page.left,(int)(u-r))/TILE,high=Math.min(page.right-1,(int)(u+r))/TILE;
            int first=Math.max(page.bottom,(int)bottom)/TILE,last=Math.min(page.top-1,(int)top)/TILE;
            for(int j=first;j<=last;j++)dirty.set(j*ROW+low,j*ROW+high+1);
            return true;
        }
        void save(int field,int layer,int side){
            int n=dirty.cardinality();if(n==0)return;
            if(n>height*ROW){
                if(texture!=0)glDeleteTextures(texture);
                height=Math.ceilDiv(n,ROW);texture=glCreateTextures(GL_TEXTURE_2D);
                glTextureStorage2D(texture,1,GL_DEPTH_COMPONENT32F,TILE*ROW,TILE*height);
            }
            for(int bit=dirty.nextSetBit(0);bit>=0;bit=dirty.nextSetBit(bit+1))saved.add(bit);
            dirty.clear();copy(field,layer,side,false);
        }
        void restore(int field,int layer,int side,boolean full){
            if(!full)copy(field,layer,side,true);
            saved.clear();
        }
        private void copy(int field,int layer,int side,boolean restore){
            int array=GL_TEXTURE_2D_ARRAY,flat=GL_TEXTURE_2D;
            for(int i=0;i<saved.size();){
                int at=saved.getInt(i),x=at%ROW*TILE,y=at/ROW*TILE,u=i%ROW*TILE,v=i/ROW*TILE,n=1;
                while(i+n<saved.size()&&(i+n)%ROW!=0&&(at+n)%ROW!=0&&saved.getInt(i+n)==at+n)n++;
                int w=Math.min(n*TILE,side-x),h=Math.min(TILE,side-y);
                if(restore)glCopyImageSubData(texture,flat,0,u,v,0,field,array,0,x,y,layer,w,h,1);
                else glCopyImageSubData(field,array,0,x,y,layer,texture,flat,0,u,v,0,w,h,1);
                i+=n;
            }
        }
        @Override public void close(){
            if(texture!=0)glDeleteTextures(texture);
            texture=height=0;dirty.clear();saved.clear();
        }
    }
}
