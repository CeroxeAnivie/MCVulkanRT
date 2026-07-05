package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.HashSet;
import java.util.HashMap;
import java.util.Iterator;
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
    private final Set<SectionKey> removedSections = new HashSet<>();
    private final Set<ChunkKey> unloadedChunks = new HashSet<>();
    private final Map<SectionKey, SectionVoxelSnapshot> sectionSnapshots = new HashMap<>();
    private long sectionDirtyMarks;
    private long blockMutationMarks;
    private long chunkPacketReplacementMarks;
    private long chunkSnapshotReplacements;
    private long chunkUnloadMarks;
    private long sectionSnapshotRemovals;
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
            ChunkKey chunkKey = new ChunkKey(chunkX, chunkZ);
            if (!unloadedChunks.contains(chunkKey)) {
                dirtyChunks.add(chunkKey);
            }
            chunkPacketReplacementMarks++;
        }
    }

    public void replaceChunkSnapshot(ChunkSnapshot snapshot) {
        synchronized (lock) {
            ChunkKey chunkKey = snapshot.chunkKey();
            dirtyChunks.add(chunkKey);
            unloadedChunks.remove(chunkKey);
            Set<SectionKey> incomingSections = new HashSet<>();
            for (SectionVoxelSnapshot section : snapshot.sections()) {
                incomingSections.add(section.key());
                sectionSnapshots.put(section.key(), section);
                dirtySections.add(section.key());
                removedSections.remove(section.key());
            }
            sectionSnapshotRemovals += removeStaleChunkSectionsLocked(chunkKey, incomingSections);
            chunkSnapshotReplacements++;
        }
    }

    public void unloadChunk(int chunkX, int chunkZ) {
        synchronized (lock) {
            ChunkKey chunkKey = new ChunkKey(chunkX, chunkZ);
            dirtyChunks.remove(chunkKey);
            removeDirtySectionsLocked(chunkKey);
            unloadedChunks.add(chunkKey);
            sectionSnapshotRemovals += removeChunkSectionsLocked(chunkKey);
            chunkUnloadMarks++;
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
            removedSections.clear();
            unloadedChunks.clear();
            fullResyncRequested = false;
            return batch;
        }
    }

    public void clear() {
        synchronized (lock) {
            dirtySections.clear();
            dirtyChunks.clear();
            removedSections.clear();
            unloadedChunks.clear();
            sectionSnapshots.clear();
            fullResyncRequested = false;
        }
    }

    public String summary() {
        return snapshotPendingUpdates().summary();
    }

    private void markSectionDirtyLocked(int sectionX, int sectionY, int sectionZ) {
        SectionKey key = new SectionKey(sectionX, sectionY, sectionZ);
        ChunkKey chunkKey = key.chunkKey();
        sectionDirtyMarks++;
        if (unloadedChunks.contains(chunkKey)) {
            return;
        }
        dirtySections.add(key);
        dirtyChunks.add(chunkKey);
    }

    private int removeChunkSectionsLocked(ChunkKey chunkKey) {
        return removeChunkSectionsLocked(chunkKey, Set.of());
    }

    private int removeStaleChunkSectionsLocked(ChunkKey chunkKey, Set<SectionKey> retainedSections) {
        return removeChunkSectionsLocked(chunkKey, retainedSections);
    }

    private int removeChunkSectionsLocked(ChunkKey chunkKey, Set<SectionKey> retainedSections) {
        int removedCount = 0;
        Iterator<Map.Entry<SectionKey, SectionVoxelSnapshot>> iterator = sectionSnapshots.entrySet().iterator();
        while (iterator.hasNext()) {
            SectionKey sectionKey = iterator.next().getKey();
            if (!sectionKey.chunkKey().equals(chunkKey) || retainedSections.contains(sectionKey)) {
                continue;
            }
            iterator.remove();
            dirtySections.remove(sectionKey);
            removedSections.add(sectionKey);
            removedCount++;
        }
        return removedCount;
    }

    private void removeDirtySectionsLocked(ChunkKey chunkKey) {
        Iterator<SectionKey> iterator = dirtySections.iterator();
        while (iterator.hasNext()) {
            if (iterator.next().chunkKey().equals(chunkKey)) {
                iterator.remove();
            }
        }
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
                removedSections,
                unloadedChunks,
                changedSnapshots,
                fullResyncRequested,
                sectionDirtyMarks,
                blockMutationMarks,
                chunkPacketReplacementMarks,
                chunkSnapshotReplacements,
                chunkUnloadMarks,
                sectionSnapshotRemovals,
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
