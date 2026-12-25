package top.ceroxe.mcvulkanrt.bridge;

import java.util.BitSet;

/** The raster's level-zero nearest wind field, from the same bytes it uploads. */
public final class TerrainWind {
    private TerrainWind() {}

    public static final class Weights {
        private final int width,height;
        private final byte[] weight;
        private Weights(int width,int height,byte[] weight){
            this.width=width;this.height=height;this.weight=weight;
        }
        static Weights fromAtlas(int width,int height,byte[] rgba){
            // No allocations/resident page on packs with no displaced vertices.
            var present=new BitSet();
            for(int p=0;p<rgba.length;p+=4)if((rgba[p+2]&255)==255&&rgba[p+3]!=0)present.set(p/4);
            if(present.isEmpty())return null;
            byte[] weights=new byte[width*height];
            for(int i=present.nextSetBit(0);i>=0;i=present.nextSetBit(i+1))weights[i]=rgba[i*4+3];
            return new Weights(width,height,weights);
        }
        public float at(float u,float v){
            int x=Math.clamp((int)Math.floor(u*width),0,width-1);
            int y=Math.clamp((int)Math.floor(v*height),0,height-1);
            return (weight[y*width+x]&255)/255f;
        }
    }

    public record Frame(Weights weights,double eyeX,double eyeY,double eyeZ,float phaseA,float phaseB){
        public static final Frame STILL=new Frame(null,0,0,0,0,0);
        public boolean enabled(){return weights!=null;}
        public boolean mayDeform(double minX,double minY,double minZ,double maxX,double maxY,double maxZ){
            double dx=eyeX-Math.clamp(eyeX,minX,maxX),dy=eyeY-Math.clamp(eyeY,minY,maxY),dz=eyeZ-Math.clamp(eyeZ,minZ,maxZ);
            return dx*dx+dy*dy+dz*dz<29*29;
        }
        float periodicX(){return (float)(eyeX%64);}
        float periodicZ(){return (float)(eyeZ%64);}
        // Vanilla GlobalSettingsUniform splits the eye into a floor integer
        // and negative fractional offset. Match terrain.vsh's addition order.
        static float relative(int origin,double eye,float local){
            int block=(int)Math.floor(eye);
            return local+(float)(origin-block)+(float)(block-eye);
        }
        public float wave(int originX,int originY,int originZ,float x,float y,float z,float weight){
            if(!enabled()||weight==0)return 0;
            float rx=relative(originX,eyeX,x),ry=relative(originY,eyeY,y),rz=relative(originZ,eyeZ,z);
            float t=Math.clamp(((float)Math.sqrt(rx*rx+ry*ry+rz*rz)-14f)/14f,0,1);
            if(t>=1)return 0;
            float wx=periodicX()+rx,wz=periodicZ()+rz;
            float carrier=(float)Math.sin(wx*.19634954f+wz*.09817477f+phaseA)
                    +.32f*(float)Math.sin(wx*-.29452431f+wz*.39269908f+phaseB);
            return carrier*(1-t*t*(3-2*t))*weight*weight;
        }
    }
    public static final float AXIS_X=.024f,AXIS_Z=.011f;
}
