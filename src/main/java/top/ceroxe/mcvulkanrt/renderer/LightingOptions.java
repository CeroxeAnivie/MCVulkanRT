package top.ceroxe.mcvulkanrt.renderer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import top.ceroxe.rt.renderer.api.ResourceData;

/** Immutable application shader options, independent of geometry and light revisions. */
public final class LightingOptions {
    private LightingOptions() {}
    public static ResourceData directOnly() { return Direct.DATA; }
    private static final class Direct { static final ResourceData DATA=create(false,0,6,.35f); }
    private record Published(LightingQuality.Settings quality, int flags, int samples, ResourceData data) {}
    private static final Published[] published=new Published[2];
    public static ResourceData production() { return production(LightingQuality.current()); }
    public static ResourceData production(LightingQuality.Settings quality) {return production(quality,false);}
    public static synchronized ResourceData production(LightingQuality.Settings quality,boolean handPass) {
        java.util.Objects.requireNonNull(quality);
        int flags=(Boolean.getBoolean("mcvulkanrt.referenceTraversal") ? 3 : 5)|32;
        // Keep the latest four-panel delivery contract without enabling physical medium transport.
        if (!top.ceroxe.mcvulkanrt.medium.MediumWorld.enabled()) flags|=2048;
        if(Boolean.getBoolean("mcvulkanrt.unboundedOpticalSegments")) flags|=256;
        if(Boolean.getBoolean("mcvulkanrt.referenceOpticalTraversal")) flags|=1536;
        if(handPass) flags|=64;
        String diagnostic=System.getProperty("mcvulkanrt.lightingDiagnostic","");
        int samples=diagnostic.equals("direct") ? 0 : quality.indirectSamples();
        if(diagnostic.equals("indirect")) flags|=16;
        int slot=handPass?1:0;var value=published[slot];
        if(value==null || !value.quality.equals(quality) || value.flags!=flags || value.samples!=samples)
            published[slot]=value=new Published(quality,flags,samples,options(flags,samples,quality.indirectDistance(),quality.indirectStrength()));
        return value.data;
    }
    public static ResourceData create(boolean dualPanel,int samples,float distance,float strength) {
        if(samples<0 || samples>8 || !Float.isFinite(distance) || distance<=0 || distance>32
                || !Float.isFinite(strength) || strength<0 || strength>4) throw new IllegalArgumentException("Invalid diffuse-light options");
        return options(dualPanel?1:0,samples,distance,strength);
    }
    private static ResourceData options(int flags,int samples,float distance,float strength) {
        return new ResourceData(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0,flags)
                .putInt(4,samples).putFloat(8,distance).putFloat(12,strength));
    }
}
