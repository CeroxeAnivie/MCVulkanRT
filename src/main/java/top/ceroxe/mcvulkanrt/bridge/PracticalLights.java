package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Cluster real luminaires and lit filter exits separately. Only section rebuilds inspect blocks. */
final class PracticalLights {
    private static final int CLUSTERS=16;
    static final int LIMIT=32;
    static final int TORCH_PAYLOAD=1<<28;
    // The exponent stays finite and normal for every level, colour and shape.
    private static final int LUMINAIRE_PAYLOAD=1<<29;
    private final int[] ranks=new int[CLUSTERS], positions=new int[CLUSTERS], colours=new int[CLUSTERS];

    void clear(){Arrays.fill(ranks,0);}
    void offer(int x,int y,int z,int level,int rgb,boolean filter){
        int bucket=(x>>3)|((z>>3)<<1)|((y>>3)<<2)|(filter?8:0);
        int dx=2*(x&7)-7,dy=2*(y&7)-7,dz=2*(z&7)-7;
        int rank=256*level-dx*dx-dy*dy-dz*dz;
        if(rank<=ranks[bucket])return;
        ranks[bucket]=rank;positions[bucket]=y*256+z*16+x;
        colours[bucket]=LUMINAIRE_PAYLOAD|(filter?Integer.MIN_VALUE:0)|(level<<24)|rgb;
    }

    static final class Nearby {
        private final float[] priority=new float[LIMIT];
        private final float[] records=new float[LIMIT*4];
        int count;
        float component(int light,int component){return records[light*4+component];}
        void clear(){count=0;}
        void include(PracticalLights section,int x0,int y0,int z0,float eyeX,float eyeY,float eyeZ){
            for(int i=0;i<CLUSTERS;i++){
                if(section.ranks[i]==0)continue;
                int cell=section.positions[i];float x=x0+(cell&15)+.5f,y=y0+(cell>>>8)+.5f,z=z0+((cell>>>4)&15)+.5f;
                float dx=x-eyeX,dy=y-eyeY,dz=z-eyeZ,dist=dx*dx+dy*dy+dz*dz;
                if(dist>=36*36)continue;
                float weight=section.ranks[i]/(32+dist);
                int k=count;
                if(k==LIMIT && priority[k-1]>=weight)continue;
                while(k>0 && priority[k-1]<weight)k--;
                int move=Math.min(count,LIMIT-1)-k;
                if(move>0){System.arraycopy(priority,k,priority,k+1,move);System.arraycopy(records,k*4,records,(k+1)*4,move*4);}
                priority[k]=weight;records[k*4]=x;records[k*4+1]=y;records[k*4+2]=z;
                records[k*4+3]=Float.intBitsToFloat(section.colours[i]);count=Math.min(LIMIT,count+1);
            }
        }
        void write(ByteBuffer frame,int offset){for(int i=0;i<count*4;i++)frame.putFloat(offset+4*i,records[i]);}
    }
}
