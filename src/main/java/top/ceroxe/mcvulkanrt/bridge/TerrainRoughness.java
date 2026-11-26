package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.Arrays;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;

/** Sparse quad metadata captured before Minecraft discards opaque UV data. */
public final class TerrainRoughness {
    public interface Writer {
        boolean mcvulkanrt$capturesRoughness();
        void mcvulkanrt$roughnessQuad(TextureAtlasSprite sprite);
    }
    public interface Mesh {
        void mcvulkanrt$roughness(Capture capture);
        Capture mcvulkanrt$takeRoughness();
    }
    public interface Sprite { byte mcvulkanrt$roughnessKind(); }

    public static final class Capture {
        private int count;
        private int[] quads=new int[16];
        private Identifier[] sprites=new Identifier[16];
        private java.util.BitSet mapped;

        public void add(int firstVertex,Identifier sprite,boolean hasMap){
            if((firstVertex&3)!=0)return;
            if(count==quads.length){quads=Arrays.copyOf(quads,count*2);sprites=Arrays.copyOf(sprites,count*2);}
            quads[count]=firstVertex/4;sprites[count]=sprite;
            if(hasMap){if(mapped==null)mapped=new java.util.BitSet();mapped.set(count);}
            count++;
        }

        public TerrainRoughness finish(ByteBuffer source,int vertexCount){
            if(count==0||quads[count-1]>=vertexCount/4)return null;
            float[] uv=mapped==null?null:new float[mapped.cardinality()*8];
            if(mapped!=null){
                int i=0;
                for(int q=mapped.nextSetBit(0);q>=0;q=mapped.nextSetBit(q+1))for(int v=0;v<4;v++){
                    int offset=source.position()+(quads[q]*4+v)*28+16;
                    uv[i++]=source.getFloat(offset);uv[i++]=source.getFloat(offset+4);
                }
            }
            return new TerrainRoughness(Arrays.copyOf(quads,count),Arrays.copyOf(sprites,count),mapped,uv);
        }
    }

    private final int[] quads;
    private final Identifier[] sprites;
    private final java.util.BitSet mapped;
    private final float[] uv;
    private TerrainRoughness(int[] quads,Identifier[] sprites,java.util.BitSet mapped,float[] uv){
        this.quads=quads;this.sprites=sprites;this.mapped=mapped;this.uv=uv;
    }

    public int size(){return quads.length;}
    public Identifier sprite(int slot){return sprites[slot];}
    public long materialId(int vertex,AtlasReader atlas){
        int slot=Arrays.binarySearch(quads,vertex/4);
        var tile=slot<0?null:atlas.roughnessTile(sprites[slot]);
        return tile==null?1:tile.opaqueMaterialId();
    }
    public boolean same(TerrainRoughness other){
        return other!=null&&Arrays.equals(quads,other.quads)&&Arrays.equals(sprites,other.sprites)
            &&java.util.Objects.equals(mapped,other.mapped)&&Arrays.equals(uv,other.uv);
    }
    public long ownedArrayBytes(){return quads.length*8L+(uv==null?0:uv.length*4L)+(mapped==null?0:mapped.size()/8L);}

    public float[] textureCoordinates(int vertexCount,AtlasReader atlas){
        if(mapped==null)return new float[0];
        float[] result=null;int offset=0;
        for(int slot=mapped.nextSetBit(0);slot>=0;slot=mapped.nextSetBit(slot+1),offset+=8){
            var tile=atlas.roughnessTile(sprites[slot]);
            if(tile==null||!tile.hasRoughnessTexture())continue;
            if(result==null)result=new float[vertexCount*2];
            for(int i=0;i<8;i+=2){
                result[quads[slot]*8+i]=(uv[offset+i]-tile.u0)/(tile.u1-tile.u0);
                result[quads[slot]*8+i+1]=(uv[offset+i+1]-tile.v0)/(tile.v1-tile.v0);
            }
        }
        return result==null?new float[0]:result;
    }
}
