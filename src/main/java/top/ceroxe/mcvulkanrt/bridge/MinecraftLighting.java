package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.state.LightmapRenderState;
import top.ceroxe.mcvulkanrt.lighting.NativeLightmapResponse;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.rt.renderer.api.ResourceData;

/** Borrow the resolved native response; immutable bytes are also the exact reuse key. */
public final class MinecraftLighting {
    public static final float DAYLIGHT_DIMMING=.55f, MOONLIGHT_DIMMING=.18f;
    private static final NativeLightmapResponse.PackedCache cache=new NativeLightmapResponse.PackedCache();
    // Version word 1 means one packed RGBA8 word per native texel. The zero header is the startup fallback.
    private static volatile ResourceData data = new ResourceData(ByteBuffer.allocate(16));
    private static volatile top.ceroxe.rt.renderer.api.NativeLightingHostResponse hostResponse;
    private static volatile float skyFactor = 1f;
    private static long diagnosticCaptureSequence;
    private static volatile String diagnosticCaptureState = "uninitialized";
    public static top.ceroxe.rt.renderer.api.NativeLightingHostResponse hostResponse(){return hostResponse;}
    public static float skyFactor(){return skyFactor;}
    // Same primary selection and response table as the submitted directional plan.
    // This is a material response, not another estimate of world visibility.
    static void writeReceiverResponse(ByteBuffer target){
        var sun=TerrainBridge.environment();
        var moon=TerrainBridge.moonlight();
        float day=DAYLIGHT_DIMMING*sun.sunIntensity();
        float night=moon==null?0:MOONLIGHT_DIMMING*moon.weight();
        if(hostResponse==null)target.putLong(0).putLong(0);
        else if(night>day)target.putFloat(.8f*night).putFloat(.9f*night).putFloat(night).putFloat(0);
        else target.putFloat(day).putFloat(day).putFloat(day).putFloat(0);
        cache.writeTo(target);
    }
    // Keep the contour reconstruction and the submitted sun disk in sync.
    public static float sunAngularRadius(float rain){
        return (.00465f+.025f*rain)*top.ceroxe.mcvulkanrt.RenderSettings.SUN_RADIUS.factor();
    }
    // Midpoint between a sky-15 vertex and its sheltered neighbour. Used only
    // when the entire native footprint misses a narrow opaque overhang.
    static float overheadGain(){
        var sun=TerrainBridge.environment();
        if(hostResponse==null || sun.sunIntensity()<=0 || sun.sunDirectionY()>-.99f || sun.sunDirectionZ()!=0)return 0;
        float sky=14.5f,shade=sky*(1-DAYLIGHT_DIMMING*sun.sunIntensity());
        return skyResponse(shade)/Math.max(.001f,skyResponse(sky));
    }
    private static float skyResponse(float sky){
        int i=(int)sky;
        int a=cache.texel(0,i),b=cache.texel(0,i+1);
        return (a&255)+(sky-i)*((b&255)-(a&255));
    }
    // HOST_VERTEX_RESPONSE_PARTIAL_SKY_V1: even total occlusion leaves this
    // much sky on a sky-15 vertex. The denominator cannot exceed one. Take
    // the minimum over all local levels (including a fully blocked lamp),
    // all channels and all brighter sky rows; don't assume a monotone LUT.
    static float openSkyGainFloor(){
        if(hostResponse==null)return 0;
        var moon=TerrainBridge.moonlight();
        float blocked=DAYLIGHT_DIMMING*TerrainBridge.environment().sunIntensity()
                +MOONLIGHT_DIMMING*(moon==null?0:moon.weight());
        float sky=15*Math.clamp(1-blocked,0f,1f);
        int row=(int)sky, next=Math.min(15,row+1);
        float minimum=1;
        for(int local=0;local<16;local++){
            int a=cache.texel(local,row), b=cache.texel(local,next);
            for(int shift=0;shift<=16;shift+=8){
                int low=(a>>>shift)&255,high=(b>>>shift)&255;
                minimum=Math.min(minimum,(low+(sky-row)*(high-low))/255f);
            }
            for(int y=next;y<=15;y++){
                int c=cache.texel(local,y);
                minimum=Math.min(minimum,Math.min(c&255,Math.min((c>>>8)&255,(c>>>16)&255))/255f);
            }
        }
        // Endpoints are rounded to one of 32 levels over [0,2].
        return Math.max(0,minimum-1f/31f-1e-4f);
    }
    public static String diagnosticCaptureState(){return diagnosticCaptureState;}
    private MinecraftLighting() {}

    // Vanilla water vision normalizes the biome tint regardless of incident light.
    // Modulate that display-space tint with the same lightmap as the submerged
    // terrain. Sample cell centres continuously, once per wet frame, not per pixel.
    public static float waterIllumination(net.minecraft.client.multiplayer.ClientLevel level,
            net.minecraft.world.phys.Vec3 eye, net.minecraft.core.BlockPos.MutableBlockPos cell) {
        if(hostResponse==null)return 1f;
        double x=eye.x-.5,y=eye.y-.5,z=eye.z-.5;
        int bx=(int)Math.floor(x),by=(int)Math.floor(y),bz=(int)Math.floor(z);
        float u=(float)(x-bx),v=(float)(y-by),w=(float)(z-bz),light=0;
        for(int i=0;i<8;i++){
            int dx=i&1,dy=(i>>1)&1,dz=i>>2;
            cell.set(bx+dx,by+dy,bz+dz);
            int block=level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK,cell);
            int sky=level.getBrightness(net.minecraft.world.level.LightLayer.SKY,cell);
            int c=cache.texel(block,sky);
            float luma=.2126f*(c&255)+.7152f*((c>>>8)&255)+.0722f*((c>>>16)&255);
            light+=luma*(dx==0?1-u:u)*(dy==0?1-v:v)*(dz==0?1-w:w);
        }
        return light/255f;
    }
    public static void capture(LightmapRenderState state) {
        long captureSequence=++diagnosticCaptureSequence;
        skyFactor=Math.clamp(state.skyFactor,0f,1f);
        if(OpticalDiagnostics.ENABLED) OpticalDiagnostics.indirectChain("lightmap-source",
                "needsUpdate",state.needsUpdate,"blockFactor",state.blockFactor,"blockLightTint",state.blockLightTint,
                "skyFactor",state.skyFactor,"skyLightColor",state.skyLightColor,"ambientColor",state.ambientColor,
                "brightness",state.brightness,"darknessEffectScale",state.darknessEffectScale,
                "nightVisionEffectIntensity",state.nightVisionEffectIntensity,"nightVisionColor",state.nightVisionColor,
                "bossOverlayWorldDarkening",state.bossOverlayWorldDarkening,"cachedSkyFactor",skyFactor);
        if (!state.needsUpdate) {
            diagnosticCaptureState="capture="+captureSequence+",needsUpdate=false,parameters="+parameters(state)
                    +",responseIdentity="+(hostResponse==null?"null":System.identityHashCode(hostResponse))
                    +",responseHash="+responseHash();
            if(OpticalDiagnostics.ENABLED)OpticalDiagnostics.indirectChain("lightmap-capture-result",
                    "capture",captureSequence,"needsUpdate",false,"effectiveChanged",false,
                    "parameters",parameters(state),"responseIdentity",hostResponse==null?"null":System.identityHashCode(hostResponse),
                    "responseHash",responseHash());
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
        if (!changed) {
            diagnosticCaptureState="capture="+captureSequence+",needsUpdate=true,effectiveChanged=false,parameters="+parameters(state)
                    +",responseIdentity="+(hostResponse==null?"null":System.identityHashCode(hostResponse))
                    +",responseHash="+responseHash();
            if(OpticalDiagnostics.ENABLED)OpticalDiagnostics.indirectChain("lightmap-capture-result",
                    "capture",captureSequence,"needsUpdate",true,"effectiveChanged",false,
                    "parameters",parameters(state),"responseIdentity",hostResponse==null?"null":System.identityHashCode(hostResponse),
                    "responseHash",responseHash());
            return;
        }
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
        diagnosticCaptureState="capture="+captureSequence+",needsUpdate=true,effectiveChanged=true,parameters="+parameters(state)
                +",responseIdentity="+System.identityHashCode(hostResponse)+",responseHash="+responseHash();
        if(OpticalDiagnostics.ENABLED)OpticalDiagnostics.indirectChain("lightmap-capture-result",
                "capture",captureSequence,"needsUpdate",true,"effectiveChanged",true,
                "parameters",parameters(state),"responseIdentity",System.identityHashCode(hostResponse),"responseHash",responseHash());
        if(ComponentTiming.ENABLED) {
            ComponentTiming.count("lightmap.publications",1);
            ComponentTiming.count("lightmap.encodedBytes",16+NativeLightmapResponse.TEXELS*4);
        }
    }
    private static NativeLightmapResponse.Parameters parameters(LightmapRenderState state){
        return new NativeLightmapResponse.Parameters(state.blockFactor,
                state.blockLightTint.x(),state.blockLightTint.y(),state.blockLightTint.z(),
                state.skyFactor,state.skyLightColor.x(),state.skyLightColor.y(),state.skyLightColor.z(),
                state.ambientColor.x(),state.ambientColor.y(),state.ambientColor.z(),
                state.brightness,state.darknessEffectScale,state.nightVisionEffectIntensity,
                state.nightVisionColor.x(),state.nightVisionColor.y(),state.nightVisionColor.z(),
                state.bossOverlayWorldDarkening);
    }
    private static String responseHash(){
        return hostResponse==null?"null":OpticalDiagnostics.inputFloats(hostResponse.values()).split(",values=",2)[0];
    }
    public static ResourceData response() { return data; }
}
