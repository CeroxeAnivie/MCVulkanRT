package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SectionRange;

/** A conservative upload envelope; newly required receivers are never delayed or dropped. */
public final class LightUploadRange {
    private LightUploadRange() {}
    public static SectionRange retain(SectionRange needed,SectionRange previous) {
        if(previous!=null && contains(previous,needed) && volume(previous)<=volume(needed)*2) return previous;
        return new SectionRange(low(needed.minX()),low(needed.minY()),low(needed.minZ()),
                high(needed.maxX()),high(needed.maxY()),high(needed.maxZ()));
    }
    private static int low(int value) {return Math.floorDiv(value,2)*2;}
    private static int high(int value) {return (int)((long)Math.floorDiv(value,2)*2+1);}
    private static boolean contains(SectionRange a,SectionRange b) {
        return a.minX()<=b.minX() && a.minY()<=b.minY() && a.minZ()<=b.minZ()
                && a.maxX()>=b.maxX() && a.maxY()>=b.maxY() && a.maxZ()>=b.maxZ();
    }
    private static double volume(SectionRange r) {
        return ((long)r.maxX()-r.minX()+1.0)*((long)r.maxY()-r.minY()+1.0)*((long)r.maxZ()-r.minZ()+1.0);
    }
}
