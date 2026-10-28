package top.ceroxe.mcvulkanrt.medium;

import java.nio.*;
import java.util.*;
import net.minecraft.core.SectionPos;
import top.ceroxe.rt.renderer.api.*;

/** Small profile table plus hardware-accelerated labelled interfaces; no API volume containment work. */
public final class MediumScene {
    private static final long BASE=1L<<50;
    private record Resident(long id,MediumGeometry.Geometry geometry) {}
    private final Map<Long,Resident> resident=new HashMap<>();
    private long seen=-1,next;
    private record Options(ResourceData lighting,MediumTransportOptions quality,long revision,ResourceData packed) {}
    private final Options[] options=new Options[2];
    public int count() {return resident.size();}
    public boolean synchronize(SceneTransaction.Builder transaction) {
        if (!MediumWorld.enabled()) return false;
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.MEDIUM_SYNC)) {
        if(seen==MediumWorld.revision()) return false;
        var current=MediumWorld.meshes();boolean changed=false;
        for(var entry:current.entrySet()) {
            var old=resident.get(entry.getKey());
            if(old!=null&&old.geometry==entry.getValue()) continue;
            long id=old==null?BASE+next++:old.id;
            transaction.upsert(entry.getValue().asset(id,1));
            if(old==null) {
                long key=entry.getKey();
                transaction.upsert(SceneInstance.builder(id,id).visibilityMask(0x20).castsShadow(false)
                        .transform(new AffineTransform(new float[]{1,0,0,SectionPos.x(key)*16,0,1,0,SectionPos.y(key)*16,0,0,1,SectionPos.z(key)*16})).build());
            }
            resident.put(entry.getKey(),new Resident(id,entry.getValue()));changed=true;
        }
        for(var iterator=resident.entrySet().iterator();iterator.hasNext();) {
            var entry=iterator.next();if(current.containsKey(entry.getKey())) continue;
            transaction.removeInstance(entry.getValue().id).removeMesh(entry.getValue().id);iterator.remove();changed=true;
        }
        seen=MediumWorld.revision();return changed;
    
        }
    }
    public ResourceData options(ResourceData lighting,MediumTransportOptions quality) {
        if (!MediumWorld.enabled()) return lighting;
        try(var diagnostic = top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.begin(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.Stage.OPTIONS)) {
        int slot=(lighting.bytes().getInt(0)&64)!=0?1:0;var previous=options[slot];
        if(previous!=null&&previous.lighting==lighting&&previous.quality.equals(quality)&&previous.revision==seen) return previous.packed;
        var profiles=MediumWorld.profiles();
        var packed=pack(lighting,quality,profiles,count());options[slot]=new Options(lighting,quality,seen,packed);
        return packed;
    
        }
    }
    public static ResourceData pack(ResourceData lighting,MediumTransportOptions quality,List<MediumProfile> profiles,int interfaces) {
        if(profiles.isEmpty()||!profiles.getFirst().equals(MediumProfile.AIR)||interfaces<0) throw new IllegalArgumentException("Invalid medium palette");
        var buffer=ByteBuffer.allocate((16+profiles.size()*16)*4).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(lighting.bytes());buffer.putInt(0,buffer.getInt(0)|128);
        buffer.putInt(16,0x4d454431).putInt(20,profiles.size()).putInt(24,quality.maxInterfaceEvents()).putInt(28,quality.scatteringSteps())
                .putFloat(32,quality.maximumDistance()).putInt(36,quality.opticalSamples()).putInt(40,interfaces);
        buffer.position(64);
        for(var profile:profiles) putProfile(buffer,profile);
        buffer.position(0);return new ResourceData(buffer);
    }
    public static void putProfile(ByteBuffer bytes,MediumProfile p) {
        bytes.putFloat(p.red()).putFloat(p.green()).putFloat(p.blue()).putFloat(p.ior())
                .putFloat(p.scatterRed()).putFloat(p.scatterGreen()).putFloat(p.scatterBlue()).putFloat(p.roughness())
                .putFloat(p.emissionRed()).putFloat(p.emissionGreen()).putFloat(p.emissionBlue()).putFloat(p.anisotropy())
                .putInt(0).putInt(0).putInt(0).putInt(0);
    }
    public void reset() {resident.clear();seen=-1;next=0;Arrays.fill(options,null);}
}
