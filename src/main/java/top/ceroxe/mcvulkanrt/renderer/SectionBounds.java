package top.ceroxe.mcvulkanrt.renderer;

import it.unimi.dsi.fastutil.ints.Int2IntAVLTreeMap;
import top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SectionRange;

/** Exact resident support extents, changed only by native section commits/removals. */
final class SectionBounds {
    private final Int2IntAVLTreeMap x = new Int2IntAVLTreeMap();
    private final Int2IntAVLTreeMap y = new Int2IntAVLTreeMap();
    private final Int2IntAVLTreeMap z = new Int2IntAVLTreeMap();
    void add(SectionRange range) { update(range, 1); }
    void remove(SectionRange range) { update(range, -1); }
    private void update(SectionRange range, int change) {
        update(x, range.minX(), change); update(x, range.maxX(), change);
        update(y, range.minY(), change); update(y, range.maxY(), change);
        update(z, range.minZ(), change); update(z, range.maxZ(), change);
    }
    private static void update(Int2IntAVLTreeMap values, int value, int change) {
        int count = values.get(value) + change;
        if (count < 0) throw new IllegalStateException("Unmatched terrain support removal");
        if (count == 0) values.remove(value); else values.put(value, count);
    }
    SectionRange range() {
        return x.isEmpty()
                ? new SectionRange(Integer.MAX_VALUE,Integer.MAX_VALUE,Integer.MAX_VALUE,
                        Integer.MIN_VALUE,Integer.MIN_VALUE,Integer.MIN_VALUE)
                : new SectionRange(x.firstIntKey(),y.firstIntKey(),z.firstIntKey(),
                        x.lastIntKey(),y.lastIntKey(),z.lastIntKey());
    }
    void clear() { x.clear(); y.clear(); z.clear(); }
}
