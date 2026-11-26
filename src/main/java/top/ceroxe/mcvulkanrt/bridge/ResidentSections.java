package top.ceroxe.mcvulkanrt.bridge;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;
import java.util.RandomAccess;

/** Dense render-thread index. Published frames share immutable pages across revisions. */
final class ResidentSections {
    private static final int SHIFT = 6, PAGE = 1 << SHIFT;
    private final Object2IntOpenHashMap<TerrainFrame.Location> indices = new Object2IntOpenHashMap<>();
    private final BitSet shared = new BitSet();
    private TerrainFrame.Section[][] pages = new TerrainFrame.Section[0][];

    ResidentSections() { indices.defaultReturnValue(-1); }

    TerrainFrame.Section get(TerrainFrame.Location key) {
        int i = indices.getInt(key);
        return i < 0 ? null : at(i);
    }

    void put(TerrainFrame.Location key, TerrainFrame.Section section) {
        int next = indices.size();
        int slot = indices.putIfAbsent(key, next);
        if (slot < 0) slot = next;
        write(slot, section);
    }

    void remove(TerrainFrame.Location key) {
        int slot = indices.removeInt(key);
        if (slot < 0) return;
        int last = indices.size();
        if (slot != last) {
            var moved = at(last);
            indices.put(moved.location(), slot);
            write(slot, moved);
        }
        write(last, null);
    }

    private TerrainFrame.Section at(int i) { return pages[i >> SHIFT][i & (PAGE - 1)]; }

    private void write(int i, TerrainFrame.Section section) {
        int page = i >> SHIFT;
        if (page >= pages.length) pages = Arrays.copyOf(pages, Math.max(page + 1, pages.length * 2));
        if (pages[page] == null) pages[page] = new TerrainFrame.Section[PAGE];
        else if (shared.get(page)) {
            pages[page] = pages[page].clone();
            shared.clear(page);
        }
        pages[page][i & (PAGE - 1)] = section;
    }

    Snapshot snapshot() {
        int count = indices.size();
        int used = (count + PAGE - 1) >> SHIFT;
        shared.set(0, used);
        return new Snapshot(Arrays.copyOf(pages, used), count);
    }

    void clear() { indices.clear(); shared.clear(); pages = new TerrainFrame.Section[0][]; }

    static final class Snapshot extends AbstractList<TerrainFrame.Section> implements RandomAccess {
        private final TerrainFrame.Section[][] pages;
        private final int size;
        private Snapshot(TerrainFrame.Section[][] pages, int size) { this.pages = pages; this.size = size; }
        @Override public int size() { return size; }
        @Override public TerrainFrame.Section get(int i) {
            Objects.checkIndex(i, size);
            return pages[i >> SHIFT][i & (PAGE - 1)];
        }
    }
}
