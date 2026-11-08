package top.ceroxe.mcvulkanrt.lighting;

import java.util.HashMap;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DynamicLightBufferTest {
    @Test void visualPowerChangesRgbWithoutShrinkingReachAndInvalidatesExactReuse() {
        var lights=new DynamicLightBuffer();
        assertTrue(lights.addObserved(this,1,2,3,15,0xff8000,.08f,.25f));
        var first=lights.finish(null);var bytes=first.bytes();
        for(int bucket=0;bucket<=bytes.getInt(4);bucket++) {
            int record=(16+bucket*8)*4;
            if(bytes.getInt(record+16)==0)continue;
            int source=bytes.getInt(record+12)*4;
            assertEquals(15,bytes.getFloat(source+12));
            assertEquals(.25f,bytes.getFloat(source+16));
            assertEquals(.25f*128/255,bytes.getFloat(source+20),.000001);
            assertEquals(.08f,bytes.getFloat(source+28));
        }
        lights.begin();lights.addObserved(this,1,2,3,15,0xff8000,.08f,.25f);
        assertSame(first,lights.finish(null));
        lights.begin();lights.addObserved(this,1,2,3,15,0xff8000,.08f,.5f);
        assertNotSame(first,lights.finish(null));
        lights.begin();assertFalse(lights.addObserved(this,1,2,3,15,0xff8000,.08f,0));
        assertEquals(0,lights.sourceCount());
        assertFalse(lights.addObserved(this,1,2,3,15,0xff8000,.08f,Float.NaN));
        assertEquals(1,lights.rejectedSources());
    }
    @Test void exactPositionsColorsDenseBucketsAndLifecycleArePreserved() {
        var lights=new DynamicLightBuffer();
        lights.add(-16.25,-.125,31.75,13.5f,0x12abfe,.125f);
        for(int i=0;i<5000;i++) lights.add(.25,.5,.75,15,0xff4400,.1f);
        var data=lights.finish(null);
        var b=data.bytes();
        assertEquals(DynamicLightBuffer.MAGIC,b.getInt(0));
        assertEquals(5001,b.getInt(8));
        int found=0;
        for(int bucket=0;bucket<=b.getInt(4);bucket++) {
            int record=(16+bucket*8)*4,count=b.getInt(record+16);
            found+=count;
            if(count!=1) continue;
            assertEquals(-2,b.getInt(record)); assertEquals(-1,b.getInt(record+4)); assertEquals(1,b.getInt(record+8));
            int source=b.getInt(record+12)*4;
            assertEquals(15.75f,b.getFloat(source)); assertEquals(15.875f,b.getFloat(source+4)); assertEquals(15.75f,b.getFloat(source+8));
            assertEquals(13.5f,b.getFloat(source+12));
            assertEquals(0x12/255f,b.getFloat(source+16)); assertEquals(0xab/255f,b.getFloat(source+20));
            assertEquals(0xfe/255f,b.getFloat(source+24)); assertEquals(.125f,b.getFloat(source+28));
        }
        assertEquals(5001,found);
        assertSame(data,lights.finish(null));
        lights.begin();
        assertEquals(0,lights.finish(null).bytes().getInt(8),"Retired sources cannot survive the next frame");
    }

    @Test void receiverBoundsMoonAndColorOnlyChangesInvalidateReuse() {
        var lights=new DynamicLightBuffer();
        var range=new BlockLightIndex.SectionRange(-1,-1,-1,1,1,1);
        lights.add(-16,0,0,15,0xff0000,0);
        lights.add(32,0,0,15,0x00ff00,0);
        lights.moon(0,1,0,.5f);
        var red=lights.finish(range);
        assertEquals(1,red.bytes().getInt(8)); assertEquals(.5f,red.bytes().getFloat(28));
        lights.begin(); lights.add(-16,0,0,15,0x0000ff,0); lights.add(32,0,0,15,0x00ff00,0); lights.moon(0,1,0,.5f);
        var blue=lights.finish(range);
        assertNotSame(red,blue);
        assertNotEquals(red.bytes(),blue.bytes());
        lights.moon(0,1,0,0);
        assertNotSame(blue,lights.finish(range));
        assertEquals(2,lights.finish(null).bytes().getInt(8),"Upload bounds must not delete the original sources");
        assertThrows(IllegalArgumentException.class,()->lights.add(Double.NaN,0,0,15,0xffffff,0));
    }

    @Test void nestedProbeRestoresStateEvenAfterFailure() {
        assertFalse(IntrinsicLightProbe.active());
        assertThrows(IllegalStateException.class,()->{
            try(var outer=IntrinsicLightProbe.open()) {
                assertTrue(IntrinsicLightProbe.active());
                try(var inner=IntrinsicLightProbe.open()) { assertTrue(IntrinsicLightProbe.active()); }
                assertTrue(IntrinsicLightProbe.active());
                throw new IllegalStateException();
            }
        });
        assertFalse(IntrinsicLightProbe.active());
    }

    @Test void invalidSourcesCannotPolluteTheNextValidFrame() {
        var lights = new DynamicLightBuffer();
        for (double bad : new double[]{Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> lights.add(bad, 0, 0, 15, 0xffffff, 0));
            assertThrows(IllegalArgumentException.class, () -> lights.add(0, bad, 0, 15, 0xffffff, 0));
            assertThrows(IllegalArgumentException.class, () -> lights.add(0, 0, bad, 15, 0xffffff, 0));
        }
        for (float bad : new float[]{Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, -.01f, 15.9375f}) {
            assertThrows(IllegalArgumentException.class, () -> lights.add(0, 0, 0, bad, 0xffffff, 0));
        }
        for (float bad : new float[]{Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, -.01f, .5001f}) {
            assertThrows(IllegalArgumentException.class, () -> lights.add(0, 0, 0, 15, 0xffffff, bad));
        }
        assertEquals(0, lights.sourceCount(), "Reject before mutating the buffer");
        lights.add(0, 0, 0, 15, 0xffffff, .5f);
        var frame = lights.finish(null);
        assertEquals(1, frame.bytes().getInt(8));
        lights.begin();
        lights.add(0, 0, 0, 0, 0xffffff, 0);
        lights.add(0, 0, 0, 15, 0, 0);
        assertEquals(0, lights.finish(null).bytes().getInt(8));
    }

    @Test void malformedNativeObservationIsIsolatedButStrictInputsStillFail() {
        var lights = new DynamicLightBuffer();
        Object source = new Object();
        lights.add(1, 2, 3, 14, 0xff8800, .03f);
        assertFalse(lights.addObserved(source, Double.NaN, 0, 0, 15, 0xffffff, 0));
        assertFalse(lights.addObserved(source, 0, 0, 0, Float.NaN, 0xffffff, 0));
        assertFalse(lights.addObserved(source, 0, 0, 0, 15, 0xffffff, Float.NaN));
        assertFalse(lights.addObserved(source, 1e300, 0, 0, 15, 0xffffff, 0));
        assertFalse(lights.addObserved(source, 0, 0, 0, 15.9375f, 0xffffff, 0));
        assertTrue(lights.addObserved(source, 4, 5, 6, 15, 0x0088ff, .5f));
        assertEquals(5, lights.rejectedSources());
        assertEquals(2, lights.finish(null).bytes().getInt(8), "Healthy sources survive an invalid observation");
        assertThrows(IllegalArgumentException.class, () -> lights.add(1e300, 0, 0, 15, 0xffffff, 0));
        lights.begin();
        assertEquals(0, lights.rejectedSources());
        assertEquals(0, lights.finish(null).bytes().getInt(8));
    }
}
