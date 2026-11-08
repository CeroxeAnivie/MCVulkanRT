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
    private MinecraftLighting() {}
    public static void capture(LightmapRenderState state) {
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
        } finally {ComponentTiming.end("lightmap.encode",encodeStarted);}
        if(ComponentTiming.ENABLED) {
            ComponentTiming.count("lightmap.publications",1);
            ComponentTiming.count("lightmap.encodedBytes",16+NativeLightmapResponse.TEXELS*4);
        }
    }
    public static ResourceData response() { return data; }
}
