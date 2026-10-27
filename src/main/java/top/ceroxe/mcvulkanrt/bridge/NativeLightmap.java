package top.ceroxe.mcvulkanrt.bridge;

import java.util.Arrays;
import net.minecraft.client.renderer.state.LightmapRenderState;
import org.joml.Vector3fc;
import top.ceroxe.rt.renderer.api.LightmapState;

/** The vanilla lightmap shader's 16x16 lookup, evaluated from its actual render state. */
public final class NativeLightmap {
    private static LightmapState current=LightmapState.fullIntensity();
    private static int[] previous;
    private static long revision;
    private NativeLightmap() {}
    public static LightmapState current() {return current;}
    public static void capture(LightmapRenderState state) {
        if(!state.needsUpdate) return;
        int[] texels=evaluate(state);
        if(Arrays.equals(previous,texels)) return;
        previous=texels;
        current=new LightmapState(++revision,texels);
    }
    public static int[] evaluate(LightmapRenderState state) {
        int[] texels=new int[256];
        for(int block=0;block<16;block++) for(int sky=0;sky<16;sky++) {
            float blockLevel=block/15f,skyLevel=sky/15f;
            float blockBrightness=curve(blockLevel)*state.blockFactor,skyBrightness=curve(skyLevel)*state.skyFactor;
            float tintMix=.9f*(2*blockLevel-1)*(2*blockLevel-1);
            float[] color=new float[3];
            for(int channel=0;channel<3;channel++) {
                float value=Math.max(component(state.ambientColor,channel),component(state.nightVisionColor,channel)*state.nightVisionEffectIntensity);
                value+=component(state.skyLightColor,channel)*skyBrightness;
                value+=(component(state.blockLightTint,channel)*(1-tintMix)+tintMix)*blockBrightness;
                value*=1-state.bossOverlayWorldDarkening*(channel==0?.3f:.4f);
                color[channel]=Math.clamp(value-state.darknessEffectScale,0,1);
            }
            float maximum=Math.max(color[0],Math.max(color[1],color[2]));
            float inverted=1-maximum,scaled=1-inverted*inverted*inverted*inverted;
            int packed=0xff000000;
            for(int channel=0;channel<3;channel++) {
                float gamma=maximum>0?color[channel]*(scaled/maximum):0;
                float value=color[channel]*(1-state.brightness)+gamma*state.brightness;
                packed|=Math.round(Math.clamp(value,0,1)*255)<<(channel*8);
            }
            texels[block*16+sky]=packed;
        }
        return texels;
    }
    private static float curve(float value) {return value/(4-3*value);}
    private static float component(Vector3fc value,int channel) {return channel==0?value.x():channel==1?value.y():value.z();}
}
