package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SectionRange;
import top.ceroxe.rt.renderer.api.NativeLightingPublication;

/** Native raster visibility only changes lighting attributes, never geometry/AS residency. */
final class TerrainReceiverDomain {
    private Long2FloatOpenHashMap previous = new Long2FloatOpenHashMap();
    private Long2FloatOpenHashMap current = new Long2FloatOpenHashMap();
    private int minX, minY, minZ, maxX, maxY, maxZ;
    TerrainReceiverDomain() { clear(); }
    void begin() {
        var swap = previous; previous = current; current = swap; current.clear();
        minX = minY = minZ = Integer.MAX_VALUE;
        maxX = maxY = maxZ = Integer.MIN_VALUE;
    }
    void select(long id, SectionRange support, float fade, List<NativeLightingPublication.Instance> output) {
        if (!Float.isFinite(fade) || fade < 0 || fade > 1) throw new IllegalArgumentException("Invalid terrain receiver fade");
        if (!previous.containsKey(id) || Float.compare(previous.get(id), fade) != 0)
            output.add(new NativeLightingPublication.Instance(id,23,fade,0,1,1,0,0));
        current.put(id,fade);
        minX = Math.min(minX,support.minX()); minY = Math.min(minY,support.minY()); minZ = Math.min(minZ,support.minZ());
        maxX = Math.max(maxX,support.maxX()); maxY = Math.max(maxY,support.maxY()); maxZ = Math.max(maxZ,support.maxZ());
    }
    /** A new off-screen mesh still contributes double-sided shadows and bounce visibility. */
    void introduce(long id, List<NativeLightingPublication.Instance> output) {
        if (!current.containsKey(id) && !previous.containsKey(id)) output.add(NativeLightingPublication.Instance.shadowOnly(id));
    }
    void finish(List<NativeLightingPublication.Instance> output) {
        for (long id : previous.keySet())
            if (!current.containsKey(id)) output.add(NativeLightingPublication.Instance.shadowOnly(id));
    }
    /** Real lifecycle removal needs no attribute update for the deleted instance. */
    void forget(long id) { previous.remove(id); current.remove(id); }
    SectionRange range() { return new SectionRange(minX,minY,minZ,maxX,maxY,maxZ); }
    void clear() { previous.clear(); current.clear(); begin(); }
}
