package top.ceroxe.mcvulkanrt.lighting;

import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** MC's display-domain 16x16 lightmap response, before the surface texture is applied. */
public final class NativeLightmapResponse {
    public static final int SIZE=16, TEXELS=SIZE*SIZE;
    private static final int COMPONENTS=SIZE*6+6;
    private static final float[] BRIGHTNESS=new float[SIZE], WHITE_MIX=new float[SIZE];
    static {
        for(int i=0;i<SIZE;i++) {
            float level=i/15f,parabola=2*level-1;
            BRIGHTNESS[i]=brightness(level);
            WHITE_MIX[i]=.9f*parabola*parabola;
        }
    }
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
        int[] packed=packed(state);float[] result=new float[TEXELS*3];
        for(int i=0;i<packed.length;i++)for(int c=0;c<3;c++)result[i*3+c]=((packed[i]>>>(c*8))&255)/255f;
        return result;
    }

    /** The native target is RGBA8_UNORM. Keep those exact bytes instead of expanding RGB to floats. */
    public static int[] packed(Parameters state) {
        int[] result=new int[TEXELS];float[] components=new float[COMPONENTS];
        prepare(state,components);fillPacked(result,components);return result;
    }

    /** Render-thread cache. A raw input change only publishes if native quantized texels change. */
    public static final class PackedCache {
        private Parameters parameters;
        private int[] values=new int[TEXELS],scratch=new int[TEXELS];
        private float[] components=new float[COMPONENTS],previousComponents=new float[COMPONENTS];
        private boolean initialized;
        public boolean update(Parameters next) {
            if(ComponentTiming.ENABLED)ComponentTiming.count("lightmap.cache.requests",1);
            if(next.equals(parameters)) {
                if(ComponentTiming.ENABLED)ComponentTiming.count("lightmap.cache.rawHit",1);
                return false;
            }
            prepare(next,components);
            parameters=next;
            // For example, a night-vision tint change with vision intensity zero has no effect.
            // This key contains the exact coefficients actually consumed below, without rounding.
            if(initialized&&java.util.Arrays.equals(components,previousComponents)) {
                if(ComponentTiming.ENABLED)ComponentTiming.count("lightmap.cache.effectiveHit",1);
                return false;
            }
            fillPacked(scratch,components);
            if(ComponentTiming.ENABLED)ComponentTiming.count("lightmap.cache.rebuilds",1);
            var oldComponents=previousComponents;previousComponents=components;components=oldComponents;
            if(initialized&&java.util.Arrays.equals(scratch,values)) {
                if(ComponentTiming.ENABLED)ComponentTiming.count("lightmap.cache.byteHit",1);
                return false;
            }
            var previous=values;values=scratch;scratch=previous;initialized=true;return true;
        }
        public int texel(int block,int sky){return values[sky*SIZE+block];}
        public void writeTo(java.nio.ByteBuffer destination){for(int value:values)destination.putInt(value);}
    }

    private static void prepare(Parameters state,float[] components) {
        // These two one-dimensional terms used to be recomputed for every one of the 256 texels.
        for(int level=0;level<SIZE;level++) {
            float block=BRIGHTNESS[level]*state.blockFactor,sky=BRIGHTNESS[level]*state.skyFactor;
            components[level]=mix(state.blockRed,1,WHITE_MIX[level])*block;
            components[SIZE+level]=mix(state.blockGreen,1,WHITE_MIX[level])*block;
            components[SIZE*2+level]=mix(state.blockBlue,1,WHITE_MIX[level])*block;
            components[SIZE*3+level]=state.skyRed*sky;
            components[SIZE*4+level]=state.skyGreen*sky;
            components[SIZE*5+level]=state.skyBlue*sky;
        }
        components[SIZE*6]=Math.max(state.ambientRed,state.nightRed*state.nightVision);
        components[SIZE*6+1]=Math.max(state.ambientGreen,state.nightGreen*state.nightVision);
        components[SIZE*6+2]=Math.max(state.ambientBlue,state.nightBlue*state.nightVision);
        components[SIZE*6+3]=state.brightness;
        components[SIZE*6+4]=state.darkness;
        components[SIZE*6+5]=state.bossDarkening;
    }
    private static void fillPacked(int[] result,float[] components) {
        float ambientR=components[SIZE*6],ambientG=components[SIZE*6+1],ambientB=components[SIZE*6+2];
        float brightness=components[SIZE*6+3],darkness=components[SIZE*6+4],boss=components[SIZE*6+5];
        for(int sky=0;sky<SIZE;sky++)for(int block=0;block<SIZE;block++) {
            float r=ambientR+components[SIZE*3+sky]+components[block];
            float g=ambientG+components[SIZE*4+sky]+components[SIZE+block];
            float b=ambientB+components[SIZE*5+sky]+components[SIZE*2+block];
            r=clamp(mix(r,r*.7f,boss)-darkness);
            g=clamp(mix(g,g*.6f,boss)-darkness);
            b=clamp(mix(b,b*.6f,boss)-darkness);
            float peak=Math.max(r,Math.max(g,b));
            // Native notGamma is color * (1-(1-max(color))^4)/max(color).
            // Define its removable zero singularity explicitly instead of emitting NaN.
            float inverse=1-peak,squared=inverse*inverse;
            float gammaScale=peak>0?(1-squared*squared)/peak:0;
            result[sky*SIZE+block]=unorm8(mix(r,r*gammaScale,brightness))
                    |(unorm8(mix(g,g*gammaScale,brightness))<<8)
                    |(unorm8(mix(b,b*gammaScale,brightness))<<16)|0xff000000;
        }
    }
    private static float brightness(float level) {return level/(4-3*level);}
    private static float mix(float a,float b,float weight) {return a*(1-weight)+b*weight;}
    private static float clamp(float value) {return Math.clamp(value,0,1);}
    private static int unorm8(float value) {return Math.round(clamp(value)*255);}
}
