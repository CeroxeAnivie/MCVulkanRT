package top.ceroxe.mcvulkanrt.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShadowOpacityMipsTest {
    @Test void extremeCutoutsKeepNativeAlphaAndConserveCoverageAtEveryScale() {
        for(int size:new int[]{1,2,7,16,63,128}) for(int pattern=0;pattern<6;pattern++) {
            byte[] input=new byte[size*size*4];int solid=0;
            for(int y=0;y<size;y++) for(int x=0;x<size;x++) {
                boolean opaque=switch(pattern) {
                    case 0->((x+y)&1)==0;case 1->x==size/2;case 2->x==y;
                    case 3->x==0 || y==0 || x==size-1 || y==size-1;
                    case 4->true;default->false;
                };
                input[(y*size+x)*4+3]=(byte)(opaque?255:0);if(opaque)solid++;
            }
            byte[] saved=input.clone();var chain=ShadowOpacityMips.build(size,size,input);
            assertArrayEquals(saved,input,"Native animation source must not be mutated");
            for(int i=0;i<size*size;i++) assertEquals(input[i*4+3],chain.rgba()[i*4+3],"Mip zero preserves exact cutout thresholds");
            int offset=0;
            for(int level=0;level<chain.levels();level++) {
                int dimension=Math.max(1,size>>level),sum=0;
                for(int i=0;i<dimension*dimension;i++) {
                    sum+=Byte.toUnsignedInt(chain.rgba()[offset+i*4]);
                    assertEquals(255,Byte.toUnsignedInt(chain.rgba()[offset+i*4+1]));
                }
                assertEquals((double)solid/(size*size),sum/(255.0*dimension*dimension),1.0/255,
                        "Coverage must include odd-dimension border texels, pattern="+pattern+" size="+size+" level="+level);
                offset+=dimension*dimension*4;
            }
            assertEquals(chain.rgba().length,offset);
        }
    }
    @Test void nonBinaryAnimationDisablesTheBinaryCoverageShortcut() {
        byte[] source=new byte[4*4*4];source[3]=25;source[7]=26;source[11]=(byte)255;
        var chain=ShadowOpacityMips.build(4,4,source);
        for(int i=0;i<chain.rgba().length;i+=4) assertEquals(0,chain.rgba()[i+1]);
        assertEquals(0,Byte.toUnsignedInt(chain.rgba()[0]));assertEquals(255,Byte.toUnsignedInt(chain.rgba()[4]));
    }
}
