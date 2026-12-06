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
        Steps visible=sampleWindow(from,delta,steps,range);
        for(long index=visible.first;index<=visible.last;index++) {
            int step=(int)index;
            double t=step/(double)steps, x=from.x+delta.x*t, y=from.y+delta.y*t, z=from.z+delta.z*t;
            if(range!=null && !range.containsPosition(x,y,z)) continue;
            buffer.addKeyedObservation(owner,SEGMENT_SLOT_BASE+step,x,y,z,level,rgb,.2f);
        }
    }

    record Steps(int first,int last) {}
    private static final Steps EMPTY=new Steps(1,0);

    // Clip only which original step indices are visited. Restarting the lattice at
    // the entry face would shift both light positions and persistent source IDs.
    static Steps sampleWindow(Vec3 from,Vec3 delta,int steps,BlockLightIndex.SectionRange range) {
        if(range==null)return new Steps(0,steps);
        double enter=0,exit=1;
        for(var axis:AXES){
            double start=from.get(axis), d=delta.get(axis);
            double lo=axis.choose(range.minX(),range.minY(),range.minZ())*16.0;
            double hi=(axis.choose(range.maxX(),range.maxY(),range.maxZ())+1.0)*16;
            if(d==0){if(start<lo || start>=hi)return EMPTY;continue;}
            double a=(lo-start)/d,b=(hi-start)/d;
            enter=Math.max(enter,Math.min(a,b));exit=Math.min(exit,Math.max(a,b));
        }
        // Outward rounding keeps tangencies and floating-point boundary samples;
        // containsPosition owns the half-open boundary exactly as in final packing.
        if(enter>1 || exit<0)return EMPTY;
        int first=(int)Math.floor(enter*steps),last=(int)Math.ceil(exit*steps);
        return first<=last?new Steps(first,last):EMPTY;
    }
    private static final net.minecraft.core.Direction.Axis[] AXES=net.minecraft.core.Direction.Axis.values();
}
