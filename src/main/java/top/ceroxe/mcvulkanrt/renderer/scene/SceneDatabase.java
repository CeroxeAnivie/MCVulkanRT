package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Renderer-owned scene database 的第一块地基。
 *
 * <p>这里不保存 Minecraft 对象引用，只保存 renderer 后端真正需要的稳定坐标键。
 * 这能防止未来 Vulkan resource 生命周期被 Minecraft world/chunk 对象生命周期拖着走。</p>
 */
public final class SceneDatabase {
    private static final long MAX_SECTION_RANGE_EXPANSION = 4096L;

    private final Object lock = new Object();
    private final Set<SectionKey> dirtySections = new HashSet<>();
    private final Set<ChunkKey> dirtyChunks = new HashSet<>();
    private final Map<SectionKey, SectionVoxelSnapshot> sectionSnapshots = new HashMap<>();
    private long sectionDirtyMarks;
    private long blockMutationMarks;
    private long chunkPacketReplacementMarks;
    private long chunkSnapshotReplacements;
    private long fullResyncRequests;
    private boolean fullResyncRequested;

    public void markSectionDirty(int sectionX, int sectionY, int sectionZ) {
        synchronized (lock) {
            markSectionDirtyLocked(sectionX, sectionY, sectionZ);
        }
    }

    public void markSectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                                      int sectionMaxX, int sectionMaxY, int sectionMaxZ) {
        int minX = Math.min(sectionMinX, sectionMaxX);
        int minY = Math.min(sectionMinY, sectionMaxY);
        int minZ = Math.min(sectionMinZ, sectionMaxZ);
        int maxX = Math.max(sectionMinX, sectionMaxX);
        int maxY = Math.max(sectionMinY, sectionMaxY);
        int maxZ = Math.max(sectionMinZ, sectionMaxZ);

        if (sectionRangeExceedsExpansionLimit(minX, minY, minZ, maxX, maxY, maxZ)) {
            /*
             * 异常巨大的 range 不能靠无限展开硬扛，否则一个畸形事件就能把 renderer
             * 的内存和日志拖垮。后续真实 extraction 会把这个标记升级为全量重建。
             */
            requestFullResync();
            return;
        }

        synchronized (lock) {
            for (long x = minX; x <= maxX; x++) {
                for (long y = minY; y <= maxY; y++) {
                    for (long z = minZ; z <= maxZ; z++) {
                        markSectionDirtyLocked((int) x, (int) y, (int) z);
                    }
                }
            }
        }
    }

    public void markBlockMutation(int blockX, int blockY, int blockZ) {
        synchronized (lock) {
            markSectionDirtyLocked(Math.floorDiv(blockX, 16), Math.floorDiv(blockY, 16), Math.floorDiv(blockZ, 16));
            blockMutationMarks++;
        }
    }

    public void markChunkPacketReplacement(int chunkX, int chunkZ) {
        synchronized (lock) {
            dirtyChunks.add(new ChunkKey(chunkX, chunkZ));
            chunkPacketReplacementMarks++;
        }
    }

    public void replaceChunkSnapshot(ChunkSnapshot snapshot) {
        synchronized (lock) {
            dirtyChunks.add(snapshot.chunkKey());
            for (SectionVoxelSnapshot section : snapshot.sections()) {
                sectionSnapshots.put(section.key(), section);
                dirtySections.add(section.key());
            }
            chunkSnapshotReplacements++;
        }
    }

    public void requestFullResync() {
        synchronized (lock) {
            fullResyncRequested = true;
            fullResyncRequests++;
        }
    }

    public SceneUpdateBatch snapshotPendingUpdates() {
        synchronized (lock) {
            return batchLocked();
        }
    }

    public SceneUpdateBatch drainPendingUpdates() {
        synchronized (lock) {
            SceneUpdateBatch batch = batchLocked();
            dirtySections.clear();
            dirtyChunks.clear();
            fullResyncRequested = false;
            return batch;
        }
    }

    public void clear() {
        synchronized (lock) {
            dirtySections.clear();
            dirtyChunks.clear();
            sectionSnapshots.clear();
            fullResyncRequested = false;
        }
    }

    public String summary() {
        return snapshotPendingUpdates().summary();
    }

    private void markSectionDirtyLocked(int sectionX, int sectionY, int sectionZ) {
        SectionKey key = new SectionKey(sectionX, sectionY, sectionZ);
        dirtySections.add(key);
        dirtyChunks.add(key.chunkKey());
        sectionDirtyMarks++;
    }

    private SceneUpdateBatch batchLocked() {
        Map<SectionKey, SectionVoxelSnapshot> changedSnapshots = new HashMap<>();
        for (SectionKey key : dirtySections) {
            SectionVoxelSnapshot snapshot = sectionSnapshots.get(key);
            if (snapshot != null) {
                changedSnapshots.put(key, snapshot);
            }
        }

        return new SceneUpdateBatch(
                dirtySections,
                dirtyChunks,
                changedSnapshots,
                fullResyncRequested,
                sectionDirtyMarks,
                blockMutationMarks,
                chunkPacketReplacementMarks,
                chunkSnapshotReplacements,
                fullResyncRequests
        );
    }

    private static long axisLength(int minInclusive, int maxInclusive) {
        return (long) maxInclusive - minInclusive + 1L;
    }

    private static boolean sectionRangeExceedsExpansionLimit(int minX, int minY, int minZ,
                                                            int maxX, int maxY, int maxZ) {
        long xLength = axisLength(minX, maxX);
        long yLength = axisLength(minY, maxY);
        long zLength = axisLength(minZ, maxZ);

        if (xLength > MAX_SECTION_RANGE_EXPANSION) {
            return true;
        }
        if (yLength > MAX_SECTION_RANGE_EXPANSION / xLength) {
            return true;
        }
        long xyLength = xLength * yLength;
        return zLength > MAX_SECTION_RANGE_EXPANSION / xyLength;
    }
}
