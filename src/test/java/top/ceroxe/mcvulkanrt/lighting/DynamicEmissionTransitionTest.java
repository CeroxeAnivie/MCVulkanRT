package top.ceroxe.mcvulkanrt.lighting;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DynamicEmissionTransitionTest {
    @Test void subBytePowerReachesTheGpuContinuouslyWithoutChangingRangeOrPosition() {
        var lights=new DynamicLightBuffer();var owner=new Object();long start=1_000_000_000L;
        lights.begin();lights.addChanging(owner,1,2,3,15,0x0088ff,.1f,.001f,start);lights.finish(null);
        lights.begin();lights.addChanging(owner,4,5,6,15,0x0088ff,.1f,.001f,start+LightTransition.DURATION_NS);
        var bytes=lights.finish(null).bytes();int source=source(bytes);
        assertEquals(4,bytes.getFloat(source));assertEquals(15,bytes.getFloat(source+12));
        assertEquals(.001f,bytes.getFloat(source+24),.00000001,"No RGB8 rounding of emission energy");
        lights.begin();lights.addChanging(owner,4,5,6,15,0x0088ff,.1f,0f,start+LightTransition.DURATION_NS);
        lights.finish(null);
        lights.begin();lights.addChanging(owner,4,5,6,15,0x0088ff,.1f,0f,start+LightTransition.DURATION_NS*3/2);
        bytes=lights.finish(null).bytes();source=source(bytes);
        assertEquals(15,bytes.getFloat(source+12));assertEquals(.0005f,bytes.getFloat(source+24),.00000001);
        lights.begin();lights.addChanging(owner,4,5,6,15,0x0088ff,.1f,0f,start+LightTransition.DURATION_NS*2);
        assertEquals(0,lights.finish(null).bytes().getInt(8));
        assertFalse(lights.addObserved(owner,0,0,0,15,0xffffff,.1f,Float.NaN));
        assertFalse(lights.addObserved(owner,0,0,0,15,0xffffff,.1f,1.1f));
    }
    private static int source(java.nio.ByteBuffer bytes) {
        for(int bucket=0;bucket<=bytes.getInt(4);bucket++) {
            int record=(DynamicLightBuffer.HEADER_WORDS+bucket*8)*4;
            if(bytes.getInt(record+16)>0) return bytes.getInt(record+12)*4;
        }
        throw new AssertionError("Missing source");
    }
    @Test void liveOffStateFadesButDisappearingOwnersNeverLeaveGhostLights() {
        var lights=new DynamicLightBuffer(); var key=new Object(); long start=1_000_000_000L;
        lights.begin(); lights.addChanging(key,0,0,0,15,0xff0000,.1f,start); lights.finish(null);
        lights.begin(); lights.addChanging(key,1,0,0,15,0xff0000,.1f,start+LightTransition.DURATION_NS); lights.finish(null);
        assertEquals(1,lights.sourceCount());
        lights.begin(); lights.addChanging(key,2,0,0,0,0xffffff,.1f,start+LightTransition.DURATION_NS); lights.finish(null);
        assertEquals(1,lights.sourceCount());
        lights.begin(); lights.addChanging(key,3,0,0,0,0xffffff,.1f,start+LightTransition.DURATION_NS*2); lights.finish(null);
        assertEquals(0,lights.sourceCount());
        lights.begin(); lights.addChanging(key,4,0,0,15,0xffffff,.1f,start+LightTransition.DURATION_NS*3); lights.finish(null);
        lights.begin(); assertEquals(0,lights.finish(null).bytes().getInt(8));
        lights.begin(); lights.addChanging(key,4,0,0,15,0xffffff,.1f,start+LightTransition.DURATION_NS*4);
        assertEquals(0,lights.sourceCount(),"A reappearing owner starts a new transition, not an old cached emitter");
    }
    @Test void particleBirthAndDeathAreContinuousAndBounded() {
        assertEquals(0,ParticleEmission.lifetimeWeight(0,40,0));
        assertEquals(.5,ParticleEmission.lifetimeWeight(0,40,1),.0001);
        assertEquals(1,ParticleEmission.lifetimeWeight(2,40,0));
        assertEquals(.5,ParticleEmission.lifetimeWeight(39,40,0),.0001);
        assertEquals(0,ParticleEmission.lifetimeWeight(40,40,0));
        assertEquals(0,ParticleEmission.lifetimeWeight(1,0,0));
    }
}
