package top.ceroxe.mcvulkanrt.lighting;

import net.minecraft.world.phys.Vec3;

/** Spatial sampling for luminous beams, never a fixed source-count truncation. */
final class LightVolumes {
    private static final int SEGMENT_SLOT_BASE=1<<28;
    private LightVolumes() {}
    static void segment(DynamicLightBuffer buffer,Object owner,Vec3 from,Vec3 to,float level,int rgb,BlockLightIndex.SectionRange range) {
        Vec3 delta=to.subtract(from);
        double length=delta.length();
        if(!Double.isFinite(length) || length<.001) return;
        int steps=(int)Math.ceil(length/2);
        for(int step=0;step<=steps;step++) {
            Vec3 p=from.add(delta.scale(step/(double)steps));
            if(range!=null && !range.contains(new BlockLightIndex.Section((int)Math.floor(p.x/16),(int)Math.floor(p.y/16),(int)Math.floor(p.z/16)))) continue;
            buffer.addKeyedObservation(owner,SEGMENT_SLOT_BASE+step,p.x,p.y,p.z,level,rgb,.2f);
        }
    }
}
