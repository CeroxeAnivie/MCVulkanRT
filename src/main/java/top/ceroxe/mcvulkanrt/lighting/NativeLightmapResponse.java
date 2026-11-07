package top.ceroxe.mcvulkanrt.lighting;

/** MC's display-domain 16x16 lightmap response, before the surface texture is applied. */
public final class NativeLightmapResponse {
    private NativeLightmapResponse() {}

    /** Values already resolved by LightmapRenderStateExtractor; no time/weather/effect model here. */
    public record Parameters(float blockFactor,float blockRed,float blockGreen,float blockBlue,
            float skyFactor,float skyRed,float skyGreen,float skyBlue,
            float ambientRed,float ambientGreen,float ambientBlue,float brightness,float darkness,
            float nightVision,float nightRed,float nightGreen,float nightBlue,float bossDarkening) {}

    /**
     * Mirrors Minecraft 26.2 assets/minecraft/shaders/core/lightmap.fsh in order.
     * Sky-major, block-minor RGB; quantization matches its RGBA8_UNORM target.
     * These values are already display-domain light multipliers: do not sRGB-decode them.
     */
    public static float[] table(Parameters state) {
        float[] result=new float[16*16*3];
        for(int sky=0;sky<16;sky++) for(int block=0;block<16;block++) {
            float blockLevel=block/15f,skyLevel=sky/15f;
            float blockBrightness=brightness(blockLevel)*state.blockFactor;
            float skyBrightness=brightness(skyLevel)*state.skyFactor;
            float parabola=2*blockLevel-1,whiteMix=.9f*parabola*parabola;
            float r=Math.max(state.ambientRed,state.nightRed*state.nightVision)
                    +state.skyRed*skyBrightness+mix(state.blockRed,1,whiteMix)*blockBrightness;
            float g=Math.max(state.ambientGreen,state.nightGreen*state.nightVision)
                    +state.skyGreen*skyBrightness+mix(state.blockGreen,1,whiteMix)*blockBrightness;
            float b=Math.max(state.ambientBlue,state.nightBlue*state.nightVision)
                    +state.skyBlue*skyBrightness+mix(state.blockBlue,1,whiteMix)*blockBrightness;
            r=clamp(mix(r,r*.7f,state.bossDarkening)-state.darkness);
            g=clamp(mix(g,g*.6f,state.bossDarkening)-state.darkness);
            b=clamp(mix(b,b*.6f,state.bossDarkening)-state.darkness);
            float peak=Math.max(r,Math.max(g,b));
            // Native notGamma is color * (1-(1-max(color))^4)/max(color).
            // Define its removable zero singularity explicitly instead of emitting NaN.
            float inverse=1-peak,squared=inverse*inverse;
            float gammaScale=peak>0?(1-squared*squared)/peak:0;
            int offset=(sky*16+block)*3;
            result[offset]=unorm(mix(r,r*gammaScale,state.brightness));
            result[offset+1]=unorm(mix(g,g*gammaScale,state.brightness));
            result[offset+2]=unorm(mix(b,b*gammaScale,state.brightness));
        }
        return result;
    }
    private static float brightness(float level) {return level/(4-3*level);}
    private static float mix(float a,float b,float weight) {return a*(1-weight)+b*weight;}
    private static float clamp(float value) {return Math.clamp(value,0,1);}
    private static float unorm(float value) {return Math.round(clamp(value)*255)/255f;}
}
