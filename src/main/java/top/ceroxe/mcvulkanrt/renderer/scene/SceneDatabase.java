package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/**
 * Renderer-owned scene database 的第一块地基。
 *
 * <p>这里不保存 Minecraft 对象引用，只保存 renderer 后端真正需要的稳定坐标键。
 * 这能防止未来 Vulkan resource 生命周期被 Minecraft world/chunk 对象生命周期拖着走。</p>
 */
public final class SceneDatabase {
    private static final long MAX_SECTION_RANGE_EXPANSION = 4096L;

    private final Set<SectionKey> dirtySections = ConcurrentHashMap.newKeySet();
    private final Set<ChunkKey> dirtyChunks = ConcurrentHashMap.newKeySet();
    private final LongAdder sectionDirtyMarks = new LongAdder();
    private final LongAdder blockMutationMarks = new LongAdder();
    private final LongAdder chunkPacketReplacementMarks = new LongAdder();
    private final LongAdder fullResyncRequests = new LongAdder();
    private final AtomicBoolean fullResyncRequested = new AtomicBoolean();

    public void markSectionDirty(int sectionX, int sectionY, int sectionZ) {
        SectionKey key = new SectionKey(sectionX, sectionY, sectionZ);
        dirtySections.add(key);
        dirtyChunks.add(key.chunkKey());
        sectionDirtyMarks.increment();
    }

    public void markSectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                                      int sectionMaxX, int sectionMaxY, int sectionMaxZ) {
        int minX = Math.min(sectionMinX, sectionMaxX);
        int minY = Math.min(sectionMinY, sectionMaxY);
        int minZ = Math.min(sectionMinZ, sectionMaxZ);
        int maxX = Math.max(sectionMinX, sectionMaxX);
        int maxY = Math.max(sectionMinY, sectionMaxY);
        int maxZ = Math.max(sectionMinZ, sectionMaxZ);

        long sectionCount = axisLength(minX, maxX) * axisLength(minY, maxY) * axisLength(minZ, maxZ);
        if (sectionCount > MAX_SECTION_RANGE_EXPANSION) {
            /*
             * 异常巨大的 range 不能靠无限展开硬扛，否则一个畸形事件就能把 renderer
             * 的内存和日志拖垮。后续真实 extraction 会把这个标记升级为全量重建。
             */
            requestFullResync();
            return;
        }

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    markSectionDirty(x, y, z);
                }
            }
        }
    }

    public void markBlockMutation(int blockX, int blockY, int blockZ) {
        markSectionDirty(Math.floorDiv(blockX, 16), Math.floorDiv(blockY, 16), Math.floorDiv(blockZ, 16));
        blockMutationMarks.increment();
    }

    public void markChunkPacketReplacement(int chunkX, int chunkZ) {
        dirtyChunks.add(new ChunkKey(chunkX, chunkZ));
        chunkPacketReplacementMarks.increment();
    }

    public void requestFullResync() {
        fullResyncRequested.set(true);
        fullResyncRequests.increment();
    }

    public void clear() {
        dirtySections.clear();
        dirtyChunks.clear();
        fullResyncRequested.set(false);
    }

    public String summary() {
        return "dirtySections=" + dirtySections.size()
                + ", dirtyChunks=" + dirtyChunks.size()
                + ", sectionMarks=" + sectionDirtyMarks.sum()
                + ", blockMutations=" + blockMutationMarks.sum()
                + ", chunkPackets=" + chunkPacketReplacementMarks.sum()
                + ", fullResync=" + fullResyncRequested.get()
                + "(" + fullResyncRequests.sum() + ")";
    }

    private static long axisLength(int minInclusive, int maxInclusive) {
        return (long) maxInclusive - minInclusive + 1L;
    }
}
