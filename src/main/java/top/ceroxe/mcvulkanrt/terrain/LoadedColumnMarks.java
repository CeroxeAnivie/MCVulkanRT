package top.ceroxe.mcvulkanrt.terrain;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.world.level.ChunkPos;

/** Only identical full-height marks from chunk-light installation, before the next extraction. */
public final class LoadedColumnMarks {
    // A pathological packet burst may do extra marks, but must not leave a large high-water allocation.
    private static final int MAX_COLUMNS = 512;
    private final LongOpenHashSet marked = new LongOpenHashSet();

    public boolean first(int x, int z) {
        if (marked.size() >= MAX_COLUMNS) marked.clear();
        return marked.add(ChunkPos.pack(x, z));
    }

    public void clear() { marked.clear(); }

    public interface Owner {
        void mcvulkanrt$markLoadedRange(int x0, int y0, int z0, int x1, int y1, int z1);
    }
}
