package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.state.LightmapRenderState;
import top.ceroxe.mcvulkanrt.lighting.NativeLightmapResponse;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.ResourceData;

/** Borrow the resolved native response; immutable bytes are also the exact reuse key. */
public final class MinecraftLighting {
    private static final NativeLightmapResponse.PackedCache cache=new NativeLightmapResponse.PackedCache();
    // Version word 1 means one packed RGBA8 word per native texel. The zero header is the startup fallback.
    private static volatile ResourceData data = new ResourceData(ByteBuffer.allocate(16));
    private static volatile top.ceroxe.rt.renderer.api.NativeLightingHostResponse hostResponse;
    private static volatile float skyFactor = 1f;
    public static top.ceroxe.rt.renderer.api.NativeLightingHostResponse hostResponse(){return hostResponse;}
    public static float skyFactor(){return skyFactor;}
    private MinecraftLighting() {}
    public static void capture(LightmapRenderState state) {
        skyFactor=Math.clamp(state.skyFactor,0f,1f);
        if (!state.needsUpdate) {
            if(ComponentTiming.ENABLED)ComponentTiming.count("lightmap.nativeClean",1);
            return;
        }
        boolean changed;
        long responseStarted=ComponentTiming.start();
        try {
            var next = new NativeLightmapResponse.Parameters(state.blockFactor,
                state.blockLightTint.x(),state.blockLightTint.y(),state.blockLightTint.z(),
                state.skyFactor,state.skyLightColor.x(),state.skyLightColor.y(),state.skyLightColor.z(),
                state.ambientColor.x(),state.ambientColor.y(),state.ambientColor.z(),
                state.brightness,state.darknessEffectScale,state.nightVisionEffectIntensity,
                state.nightVisionColor.x(),state.nightVisionColor.y(),state.nightVisionColor.z(),
                    state.bossOverlayWorldDarkening);
            changed=cache.update(next);
        } finally {ComponentTiming.end("lightmap.response",responseStarted);}
        if (!changed) return;
        long encodeStarted=ComponentTiming.start();
        try {
            var bytes = ByteBuffer.allocate(16+NativeLightmapResponse.TEXELS*4).order(ByteOrder.LITTLE_ENDIAN);
            bytes.putInt(0x4d434c4d).putInt(16).putInt(16).putInt(1);
            cache.writeTo(bytes);
            bytes.flip(); data=new ResourceData(bytes);
            float[] values=new float[NativeLightmapResponse.TEXELS*3];
            for(int sky=0;sky<16;sky++)for(int block=0;block<16;block++) {
                int packed=cache.texel(block,sky);
                for(int c=0;c<3;c++)values[(sky*16+block)*3+c]=((packed>>>(c*8))&255)/255f;
            }
            hostResponse=new top.ceroxe.rt.renderer.api.NativeLightingHostResponse(values);
        } finally {ComponentTiming.end("lightmap.encode",encodeStarted);}
        if(ComponentTiming.ENABLED) {
            ComponentTiming.count("lightmap.publications",1);
            ComponentTiming.count("lightmap.encodedBytes",16+NativeLightmapResponse.TEXELS*4);
        }
    }
    public static ResourceData response() { return data; }
}
