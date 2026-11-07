package top.ceroxe.mcvulkanrt.bridge;

import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class SpriteUvIndexTest {
    private static boolean contains(float[] b,int i,float u,float v) {
        int p=i*4;return u>=b[p]&&u<=b[p+2]&&v>=b[p+1]&&v<=b[p+3];
    }
    private static void compare(SpriteUvIndex index,float[] bounds,float u,float v) {
        int expected=-1,actual=-1;
        for(int i=0;i<bounds.length/4;i++) if(contains(bounds,i,u,v)){expected=i;break;}
        for(int i:index.candidates(u,v)) if(contains(bounds,i,u,v)){actual=i;break;}
        assertEquals(expected,actual,"UV "+u+","+v);
    }
    @Test void exactEdgesCornersAndAdjacentFloatsKeepOriginalPriority() {
        float[] b={0,0,.5f,.5f, .5f,0,1,.5f, 0,.5f,.5f,1, .5f,.5f,1,1, .25f,.25f,.75f,.75f};
        var index=new SpriteUvIndex(32,32,b);
        for(float u:new float[]{-.1f,0,Math.nextDown(.5f),.5f,Math.nextUp(.5f),1,1.1f,Float.NaN})
            for(float v:new float[]{-.1f,0,Math.nextDown(.5f),.5f,Math.nextUp(.5f),1,1.1f,Float.NaN})compare(index,b,u,v);
    }
    @Test void randomUnalignedSpritesAndNonPowerOfTwoAtlasesMatchLinearOracle() {
        var random=new Random(20261106);
        for(int width:new int[]{31,257,1024}) {
            int height=width+18;float[] b=new float[300*4];
            for(int i=0;i<b.length;i+=4) {
                b[i]=random.nextFloat();b[i+1]=random.nextFloat();
                b[i+2]=Math.min(1,b[i]+random.nextFloat()*.2f);b[i+3]=Math.min(1,b[i+1]+random.nextFloat()*.2f);
            }
            var index=new SpriteUvIndex(width,height,b);
            for(int i=0;i<10000;i++)compare(index,b,random.nextFloat(),random.nextFloat());
            for(int i=0;i<b.length;i+=4) for(float u:new float[]{b[i],Math.nextUp(b[i]),b[i+2],Math.nextDown(b[i+2])})
                for(float v:new float[]{b[i+1],Math.nextUp(b[i+1]),b[i+3],Math.nextDown(b[i+3])})compare(index,b,u,v);
        }
    }
    @Test void ordinaryTileLookupDoesNotVisitWholeAtlas() {
        float[] b=new float[64*64*4];
        for(int y=0;y<64;y++)for(int x=0;x<64;x++) {
            int p=(y*64+x)*4;b[p]=x/64f;b[p+1]=y/64f;b[p+2]=(x+1)/64f;b[p+3]=(y+1)/64f;
        }
        var index=new SpriteUvIndex(1024,1024,b);
        assertTrue(index.candidates(.123f,.456f).length<=4);
        compare(index,b,.5f,.5f);
    }
}
