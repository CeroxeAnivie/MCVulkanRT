package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Cluster real luminaires and lit filter exits separately. Only section rebuilds inspect blocks. */
final class PracticalLights {
    private static final int CLUSTERS=16;
    static final int LIMIT=32;
    // The camera-local field's far corner is about 76 blocks away. Include the
    // 24-block practical-light reach beyond it so edge entities keep their lamps.
    static final float EYE_REACH=100f;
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

    /** Add a moving source directly; dynamic emitters do not belong to a chunk section. */
    void offer(double x,double y,double z,int level,int rgb){
        int cellX=(int)Math.floor(x),cellY=(int)Math.floor(y),cellZ=(int)Math.floor(z);
        int bucket=(cellX>>3)|((cellZ>>3)<<1)|((cellY>>3)<<2);
        int dx=2*(cellX&7)-7,dy=2*(cellY&7)-7,dz=2*(cellZ&7)-7;
        int rank=256*level-dx*dx-dy*dy-dz*dz;
        if(rank<=ranks[bucket])return;
        ranks[bucket]=rank;positions[bucket]=cellY*256+cellZ*16+cellX;
        colours[bucket]=LUMINAIRE_PAYLOAD|(level<<24)|(rgb&0xffffff);
    }

    static final class Nearby {
        private static final int BUCKETS=4,PER_BUCKET=LIMIT/BUCKETS;
        private final float[] priority=new float[LIMIT];
        private final float[] records=new float[LIMIT*4];
        private final int[] bucketCounts=new int[BUCKETS];
        int count;
        float component(int light,int component){return records[light*4+component];}
        void clear(){count=0;Arrays.fill(bucketCounts,0);}
        void include(PracticalLights section,int x0,int y0,int z0,float eyeX,float eyeY,float eyeZ){
            for(int i=0;i<CLUSTERS;i++){
                if(section.ranks[i]==0)continue;
                int cell=section.positions[i];float x=x0+(cell&15)+.5f,y=y0+(cell>>>8)+.5f,z=z0+((cell>>>4)&15)+.5f;
                float dx=x-eyeX,dy=y-eyeY,dz=z-eyeZ,dist=dx*dx+dy*dy+dz*dz;
                if(dist>=EYE_REACH*EYE_REACH)continue;
                float weight=section.ranks[i]/(32+dist);
                // Stratify by horizontal quadrant. A global top-32 near the eye
                // can otherwise omit every lamp beside an entity at the field edge.
                int bucket=(dx>=0?1:0)|(dz>=0?2:0),base=bucket*PER_BUCKET;
                int used=bucketCounts[bucket],k=Math.min(used,PER_BUCKET-1);
                if(used==PER_BUCKET && priority[base+used-1]>=weight)continue;
                while(k>0 && priority[base+k-1]<weight)k--;
                int move=Math.min(used,PER_BUCKET-1)-k;
                if(move>0){System.arraycopy(priority,base+k,priority,base+k+1,move);System.arraycopy(records,(base+k)*4,records,(base+k+1)*4,move*4);}
                int at=base+k;priority[at]=weight;records[at*4]=x;records[at*4+1]=y;records[at*4+2]=z;
                records[at*4+3]=Float.intBitsToFloat(section.colours[i]);
                if(used<PER_BUCKET){bucketCounts[bucket]=used+1;count++;}
            }
        }
        void include(double x,double y,double z,int level,int rgb,float eyeX,float eyeY,float eyeZ){
            float dx=(float)x-eyeX,dy=(float)y-eyeY,dz=(float)z-eyeZ,dist=dx*dx+dy*dy+dz*dz;
            if(dist>=EYE_REACH*EYE_REACH)return;
            int cellX=(int)Math.floor(x),cellY=(int)Math.floor(y),cellZ=(int)Math.floor(z);
            int ox=2*(cellX&7)-7,oy=2*(cellY&7)-7,oz=2*(cellZ&7)-7;
            float weight=(256f*level-ox*ox-oy*oy-oz*oz)/(32+dist);
            int bucket=(dx>=0?1:0)|(dz>=0?2:0),base=bucket*PER_BUCKET;
            int used=bucketCounts[bucket],k=Math.min(used,PER_BUCKET-1);
            if(used==PER_BUCKET&&priority[base+used-1]>=weight)return;
            while(k>0&&priority[base+k-1]<weight)k--;
            int move=Math.min(used,PER_BUCKET-1)-k;
            if(move>0){System.arraycopy(priority,base+k,priority,base+k+1,move);System.arraycopy(records,(base+k)*4,records,(base+k+1)*4,move*4);}
            int at=base+k;priority[at]=weight;records[at*4]=(float)x;records[at*4+1]=(float)y;records[at*4+2]=(float)z;
            records[at*4+3]=Float.intBitsToFloat(LUMINAIRE_PAYLOAD|(level<<24)|(rgb&0xffffff));
            if(used<PER_BUCKET){bucketCounts[bucket]=used+1;count++;}
        }
        void write(ByteBuffer frame,int offset){
            int out=0;
            for(int rank=0;rank<PER_BUCKET;rank++)for(int bucket=0;bucket<BUCKETS;bucket++){
                if(rank>=bucketCounts[bucket])continue;
                int start=(bucket*PER_BUCKET+rank)*4;
                for(int component=0;component<4;component++)frame.putFloat(offset+out++*4,records[start+component]);
            }
        }
    }
}
