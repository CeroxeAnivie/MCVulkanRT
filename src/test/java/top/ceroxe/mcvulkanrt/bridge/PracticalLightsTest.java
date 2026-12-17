package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PracticalLightsTest {
    @Test void keepsEmittersNearTheFarEdgeOfTheEntityLightingField(){
        var section=new PracticalLights();
        section.offer(8,0,0,15,0xff8040,false);
        var nearby=new PracticalLights.Nearby();

        nearby.include(section,80,0,0,0,0,0);

        assertEquals(1,nearby.count,"A visible surface near the field edge must retain its local emitter");
        var packed=ByteBuffer.allocate(PracticalLights.LIMIT*16).order(ByteOrder.nativeOrder());nearby.write(packed,0);
        assertEquals(88.5f,packed.getFloat(0),.001f);
        assertEquals(0xff8040,Float.floatToRawIntBits(packed.getFloat(12))&0xffffff);
    }

    @Test void rejectsEmittersOutsideThePublishedCameraField(){
        var section=new PracticalLights();
        section.offer(15,0,0,15,0xffffff,false);
        var nearby=new PracticalLights.Nearby();

        nearby.include(section,112,0,0,0,0,0);

        assertEquals(0,nearby.count,"Extending emitter reach must stay within the published camera field");
    }

    @Test void preservesCandidatesAcrossAllCameraOctants(){
        var nearby=new PracticalLights.Nearby();
        for(int octant=0;octant<8;octant++){
            var section=new PracticalLights();
            int x=(octant&1)==0?0:15,y=(octant&2)==0?0:15,z=(octant&4)==0?0:15;
            section.offer(x,y,z,15,0xff8040,false);
            nearby.include(section,((octant&1)==0?-1:1)*16,((octant&2)==0?-1:1)*16,
                    ((octant&4)==0?-1:1)*16,0,0,0);
        }

        assertEquals(8,nearby.count);
        var packed=ByteBuffer.allocate(PracticalLights.LIMIT*16).order(ByteOrder.nativeOrder());nearby.write(packed,0);
        for(int i=0;i<8;i++)assertEquals(0xff8040,Float.floatToRawIntBits(packed.getFloat(i*16+12))&0xffffff);
    }

    @Test void admitsMovingRgbEmittersIntoTheColoredReceiverTable(){
        var nearby=new PracticalLights.Nearby();
        nearby.include(2.5,1.5,-3.5,15,0x2040ff,0,0,0);
        var packed=ByteBuffer.allocate(PracticalLights.LIMIT*16).order(ByteOrder.nativeOrder());
        nearby.write(packed,0);
        assertEquals(1,nearby.count);
        assertEquals(0x2040ff,Float.floatToRawIntBits(packed.getFloat(12))&0xffffff);
        assertEquals(15,Float.floatToRawIntBits(packed.getFloat(12))>>>24&15);
    }
}
