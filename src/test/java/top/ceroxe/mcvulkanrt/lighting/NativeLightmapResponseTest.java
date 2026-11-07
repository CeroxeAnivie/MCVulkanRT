package top.ceroxe.mcvulkanrt.lighting;

import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.NativeLightingHostResponse;
import top.ceroxe.rt.renderer.api.NativeLightingPlan;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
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
    @Test void placementHandsAndDroppedHaveTheSameNativeTargetAcrossDayNightGammaAndVision() {
        var style=TerrainRenderer.directPlan(1,1,null).style();
        for(var parameters:new NativeLightmapResponse.Parameters[]{
                state(1,1,.04f,0,0,0,0),state(1,1,.04f,1,0,0,0),
                state(1,.05f,.04f,0,0,0,0),state(1,.05f,.04f,1,0,0,0),
                state(1,.05f,.04f,.5f,0,.6f,0)}) {
            var response=new NativeLightingHostResponse(NativeLightmapResponse.table(parameters));
            for(float sky:new float[]{0,.4f,1}) for(float emitted:new float[]{0,.2f,.5f,14/15f,1})
                for(int channel=0;channel<3;channel++) {
                    float placed=response.sample(channel,emitted,sky)
                            *response.directGain(style,channel,emitted,sky,1,0,emitted,0,true,0,1);
                    float moving=response.sample(channel,0,sky)
                            *response.directGain(style,channel,0,sky,1,0,emitted,emitted,false,0,1);
                    assertEquals(placed,moving,1e-6f,
                            "The same target response must not depend on the source being baked, held or dropped");
                }
        }
    }
    @Test void darkNightResponseCanExceedLegacyGainCeilingWithoutClippingTheSource() {
        var style=TerrainRenderer.directPlan(1,1,null).style();
        var response=new NativeLightingHostResponse(NativeLightmapResponse.table(state(1,0,.04f,0,0,0,0)));
        float gain=response.directGain(style,0,0,0,1,0,1,1,false,0,1);
        assertTrue(gain>15.65f);
        var encoding=NativeLightingPlan.Encoding.COMPACT_RESPONSE_UNORM8;
        float decoded=style.decodeGain8(style.encodeGain8(gain,encoding),encoding);
        assertEquals(1,response.sample(0,0,0)*gain,1e-6f);
        assertEquals(1,response.sample(0,0,0)*decoded,.023f,
                "Wide compact quantization has at most about 2.3% relative error above neutral");
    }
    @Test void missingStaticSourcesPreserveBakedLightAndZeroResponseStaysFinite() {
        var style=TerrainRenderer.directPlan(1,1,null).style();
        var response=new NativeLightingHostResponse(NativeLightmapResponse.table(state(1,0,.04f,0,0,0,0)));
        assertEquals(1,response.directGain(style,0,.7f,0,1,0,.2f,.2f,false,0,1));
        var black=new NativeLightingHostResponse(NativeLightmapResponse.table(state(1,0,0,0,0,0,0)));
        assertEquals(1,black.directGain(style,0,0,0,1,0,0,0,false,0,1));
        assertEquals(style.maximumGain(),black.directGain(style,0,0,0,1,0,1,1,false,0,1));
    }
}
