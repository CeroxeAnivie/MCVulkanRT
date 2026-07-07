package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Renderer-owned scene database 的第一块地基。
 *
 * <p>这里不保存 Minecraft 对象引用，只保存 renderer 后端真正需要的稳定坐标键。
 * 这能防止未来 Vulkan resource 生命周期被 Minecraft world/chunk 对象生命周期拖着走。</p>
 */
public final class SceneDatabase {
    private static final long MAX_SECTION_RANGE_EXPANSION = 4096L;
    private static final String REBUILD_ON_RENDER_DIRTY_PROPERTY =
            "mcvulkanrt.scene.rebuildOnRenderDirty.enabled";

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

    public void markRenderSectionDirty(int sectionX, int sectionY, int sectionZ) {
        synchronized (lock) {
            if (rebuildOnRenderDirtyEnabled()) {
                markSectionDirtyLocked(sectionX, sectionY, sectionZ);
                return;
            }
            sectionDirtyMarks++;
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

    public void markRenderSectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                                            int sectionMaxX, int sectionMaxY, int sectionMaxZ) {
        if (rebuildOnRenderDirtyEnabled()) {
            markSectionRangeDirty(sectionMinX, sectionMinY, sectionMinZ, sectionMaxX, sectionMaxY, sectionMaxZ);
            return;
        }

        int minX = Math.min(sectionMinX, sectionMaxX);
        int minY = Math.min(sectionMinY, sectionMaxY);
        int minZ = Math.min(sectionMinZ, sectionMaxZ);
        int maxX = Math.max(sectionMinX, sectionMaxX);
        int maxY = Math.max(sectionMinY, sectionMaxY);
        int maxZ = Math.max(sectionMinZ, sectionMaxZ);
        synchronized (lock) {
            sectionDirtyMarks += cappedSectionRangeVolume(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    public void markBlockMutation(int blockX, int blockY, int blockZ) {
        synchronized (lock) {
            markSectionDirtyLocked(Math.floorDiv(blockX, 16), Math.floorDiv(blockY, 16), Math.floorDiv(blockZ, 16));
            blockMutationMarks++;
        }
    }

    public void replaceBlockMutationSectionSnapshot(SectionVoxelSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        synchronized (lock) {
            blockMutationMarks++;
            replaceSectionSnapshotLocked(snapshot);
        }
    }

    public void removeBlockMutationSectionSnapshot(SectionKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (lock) {
            blockMutationMarks++;
            removeSectionSnapshotLocked(key);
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
                replaceSectionSnapshotLocked(section);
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

    public Map<FaceDirection, SectionVoxelSnapshot> snapshotNeighborSections(SectionKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (lock) {
            EnumMap<FaceDirection, SectionVoxelSnapshot> neighbors = new EnumMap<>(FaceDirection.class);
            for (FaceDirection direction : FaceDirection.values()) {
                SectionVoxelSnapshot snapshot = sectionSnapshots.get(neighborKey(key, direction));
                if (snapshot != null) {
                    neighbors.put(direction, snapshot);
                }
            }
            return Map.copyOf(neighbors);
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

    private void replaceSectionSnapshotLocked(SectionVoxelSnapshot snapshot) {
        SectionKey key = snapshot.key();
        ChunkKey chunkKey = key.chunkKey();
        if (unloadedChunks.contains(chunkKey)) {
            return;
        }
        sectionSnapshots.put(key, snapshot);
        dirtySections.add(key);
        dirtyChunks.add(chunkKey);
        removedSections.remove(key);
        markExistingNeighborSectionsDirtyLocked(key);
    }

    private void removeSectionSnapshotLocked(SectionKey key) {
        ChunkKey chunkKey = key.chunkKey();
        if (unloadedChunks.contains(chunkKey)) {
            return;
        }
        dirtySections.remove(key);
        if (sectionSnapshots.remove(key) != null) {
            removedSections.add(key);
            dirtyChunks.add(chunkKey);
            sectionSnapshotRemovals++;
            markExistingNeighborSectionsDirtyLocked(key);
        }
    }

    private int removeChunkSectionsLocked(ChunkKey chunkKey) {
        return removeChunkSectionsLocked(chunkKey, Set.of());
    }

    private int removeStaleChunkSectionsLocked(ChunkKey chunkKey, Set<SectionKey> retainedSections) {
        return removeChunkSectionsLocked(chunkKey, retainedSections);
    }

    private int removeChunkSectionsLocked(ChunkKey chunkKey, Set<SectionKey> retainedSections) {
        int removedCount = 0;
        List<SectionKey> removedKeys = new ArrayList<>();
        Iterator<Map.Entry<SectionKey, SectionVoxelSnapshot>> iterator = sectionSnapshots.entrySet().iterator();
        while (iterator.hasNext()) {
            SectionKey sectionKey = iterator.next().getKey();
            if (!sectionKey.chunkKey().equals(chunkKey) || retainedSections.contains(sectionKey)) {
                continue;
            }
            iterator.remove();
            dirtySections.remove(sectionKey);
            removedSections.add(sectionKey);
            removedKeys.add(sectionKey);
            removedCount++;
        }
        for (SectionKey removedKey : removedKeys) {
            markExistingNeighborSectionsDirtyLocked(removedKey);
        }
        return removedCount;
    }

    private void markExistingNeighborSectionsDirtyLocked(SectionKey key) {
        for (FaceDirection direction : FaceDirection.values()) {
            SectionKey neighborKey = neighborKey(key, direction);
            if (sectionSnapshots.containsKey(neighborKey)) {
                dirtySections.add(neighborKey);
                dirtyChunks.add(neighborKey.chunkKey());
            }
        }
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

    private static SectionKey neighborKey(SectionKey key, FaceDirection direction) {
        return new SectionKey(
                key.x() + direction.stepX(),
                key.y() + direction.stepY(),
                key.z() + direction.stepZ()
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

    private static long cappedSectionRangeVolume(int minX, int minY, int minZ,
                                                 int maxX, int maxY, int maxZ) {
        long xLength = axisLength(minX, maxX);
        long yLength = axisLength(minY, maxY);
        long zLength = axisLength(minZ, maxZ);
        if (xLength > MAX_SECTION_RANGE_EXPANSION) {
            return MAX_SECTION_RANGE_EXPANSION;
        }
        long xy = xLength * Math.min(yLength, Math.max(1L, MAX_SECTION_RANGE_EXPANSION / xLength));
        if (xy >= MAX_SECTION_RANGE_EXPANSION) {
            return MAX_SECTION_RANGE_EXPANSION;
        }
        return Math.min(MAX_SECTION_RANGE_EXPANSION, xy * zLength);
    }

    private static boolean rebuildOnRenderDirtyEnabled() {
        return Boolean.getBoolean(REBUILD_ON_RENDER_DIRTY_PROPERTY);
    }
}
