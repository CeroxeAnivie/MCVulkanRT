package top.ceroxe.mcvulkanrt.lighting;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeLightmapResponseTest {
    private static NativeLightmapResponse.Parameters state(float blockFactor,float skyFactor,float ambient,
            float gamma,float darkness,float vision,float boss) {
        return new NativeLightmapResponse.Parameters(blockFactor,1,1,1,skyFactor,1,1,1,
                ambient,ambient,ambient,gamma,darkness,vision,1,1,1,boss);
    }
    private static void rgb(float[] table,int block,int sky,int r,int g,int b) {
        int offset=(sky*16+block)*3;
        assertEquals(r/255f,table[offset]);
        assertEquals(g/255f,table[offset+1]);
        assertEquals(b/255f,table[offset+2]);
    }
    @Test void blackResponseHasNoNaNAndKeepsNativeQuantization() {
        float[] black=NativeLightmapResponse.table(state(0,0,0,1,0,0,0));
        assertEquals(16*16*3,black.length);
        for(float value:black) {assertTrue(Float.isFinite(value));assertEquals(0,value);}
        rgb(NativeLightmapResponse.table(state(0,0,.04f,0,0,0,0)),0,0,10,10,10);
    }
    @Test void skyAndBlockCoordinatesMatchNativeShaderTexels() {
        float[] table=NativeLightmapResponse.table(state(1,.5f,0,0,0,0,0));
        rgb(table,0,0,0,0,0);
        // get_brightness(7/15) = 7/39; sky level 15 is half intensity.
        rgb(table,7,0,46,46,46);
        rgb(table,0,15,128,128,128);
        rgb(table,15,0,255,255,255);
    }
    @Test void gammaUsesNativeCommonRgbScaleAfterClamping() {
        float[] table=NativeLightmapResponse.table(state(0,0,.25f,1,0,0,0));
        // Native notGamma(.25) = 1 - .75^4 = .68359375.
        rgb(table,0,0,174,174,174);
        float[] halfway=NativeLightmapResponse.table(state(0,0,.25f,.5f,0,0,0));
        rgb(halfway,0,0,119,119,119);
    }
    @Test void resolvedNightVisionDarknessAndBossValuesAreUsedDirectly() {
        rgb(NativeLightmapResponse.table(state(0,0,.04f,0,0,.6f,0)),0,0,153,153,153);
        rgb(NativeLightmapResponse.table(state(0,0,.5f,0,.1f,0,1)),0,0,64,51,51);
        var colored=new NativeLightmapResponse.Parameters(0,1,1,1,.6f,.1f,.2f,1,
                0,0,0,0,0,0,1,1,1,0);
        rgb(NativeLightmapResponse.table(colored),0,15,15,31,153);
    }
    @Test void fullDaylightHasNoAdditionalBlockLightHighlightBudget() {
        float[] table=NativeLightmapResponse.table(state(1,1,.04f,.6f,0,0,0));
        for(int block=0;block<16;block++) rgb(table,block,15,255,255,255);
        // Saturated native day response is identical before/after a local source.
        for(int channel=0;channel<3;channel++)
            assertEquals(table[(15*16)*3+channel],table[(15*16+15)*3+channel]);
    }
    @Test void packedTableKeepsEveryQuantizedChannelOfTheOriginalCalculation() {
        var random=new java.util.Random(0x4d434c4dL);
        for(int sample=0;sample<128;sample++) {
            var p=new NativeLightmapResponse.Parameters(random.nextFloat()*1.5f,random.nextFloat(),random.nextFloat(),random.nextFloat(),
                    random.nextFloat()*1.5f,random.nextFloat(),random.nextFloat(),random.nextFloat(),
                    random.nextFloat()*.5f,random.nextFloat()*.5f,random.nextFloat()*.5f,
                    random.nextFloat(),random.nextFloat()*.5f,random.nextFloat(),
                    random.nextFloat(),random.nextFloat(),random.nextFloat(),random.nextFloat());
            assertArrayEquals(reference(p),NativeLightmapResponse.table(p),"Exact native UNORM texels, sample="+sample);
            int[] packed=NativeLightmapResponse.packed(p);float[] table=NativeLightmapResponse.table(p);
            for(int i=0;i<packed.length;i++) {
                assertEquals(255,packed[i]>>>24);
                for(int c=0;c<3;c++)assertEquals(table[i*3+c],((packed[i]>>>(c*8))&255)/255f);
            }
        }
    }
    @Test void cachePublishesOnlyForAnActualNativeByteChangeButNeverHidesFlicker() {
        var cache=new NativeLightmapResponse.PackedCache();
        var first=state(0,0,.04f,0,0,0,0);
        assertTrue(cache.update(first));
        assertFalse(cache.update(first));
        var inactiveTint=new NativeLightmapResponse.Parameters(0,1,1,1,0,1,1,1,.04f,.04f,.04f,0,0,0,0,.4f,.9f,0);
        assertFalse(cache.update(inactiveTint));
        assertFalse(cache.update(state(0,0,.040001f,0,0,0,0)),"Different raw inputs with identical UNORM output reuse exact bytes");
        assertTrue(cache.update(state(0,0,.05f,0,0,0,0)),"A real native byte change must publish");
        assertEquals(13,cache.texel(0,0)&255);
        assertTrue(cache.update(state(1,0,0,0,0,0,0)));
        int before=cache.texel(7,0);
        assertTrue(cache.update(state(.8f,0,0,0,0,0,0)),"Real block-light flicker must not be quantized away at the input");
        assertNotEquals(before,cache.texel(7,0));
    }
    /** The pre-optimization implementation, kept independent of the packed builder. */
    private static float[] reference(NativeLightmapResponse.Parameters p) {
        float[] out=new float[16*16*3];
        for(int sky=0;sky<16;sky++)for(int block=0;block<16;block++) {
            float bl=block/15f,sl=sky/15f,bb=bl/(4-3*bl)*p.blockFactor(),sb=sl/(4-3*sl)*p.skyFactor();
            float parabola=2*bl-1,w=.9f*parabola*parabola;
            float r=Math.max(p.ambientRed(),p.nightRed()*p.nightVision())+p.skyRed()*sb+mix(p.blockRed(),1,w)*bb;
            float g=Math.max(p.ambientGreen(),p.nightGreen()*p.nightVision())+p.skyGreen()*sb+mix(p.blockGreen(),1,w)*bb;
            float b=Math.max(p.ambientBlue(),p.nightBlue()*p.nightVision())+p.skyBlue()*sb+mix(p.blockBlue(),1,w)*bb;
            r=Math.clamp(mix(r,r*.7f,p.bossDarkening())-p.darkness(),0,1);
            g=Math.clamp(mix(g,g*.6f,p.bossDarkening())-p.darkness(),0,1);
            b=Math.clamp(mix(b,b*.6f,p.bossDarkening())-p.darkness(),0,1);
            float peak=Math.max(r,Math.max(g,b)),inverse=1-peak,squared=inverse*inverse,scale=peak>0?(1-squared*squared)/peak:0;
            int i=(sky*16+block)*3;
            out[i]=Math.round(Math.clamp(mix(r,r*scale,p.brightness()),0,1)*255)/255f;
            out[i+1]=Math.round(Math.clamp(mix(g,g*scale,p.brightness()),0,1)*255)/255f;
            out[i+2]=Math.round(Math.clamp(mix(b,b*scale,p.brightness()),0,1)*255)/255f;
        }
        return out;
    }
    private static float mix(float a,float b,float w){return a*(1-w)+b*w;}
}
