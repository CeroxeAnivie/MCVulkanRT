package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Objects;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Renderer backend 每帧可以消费的 scene update 快照。
 *
 * <p>batch 是不可变的，避免后端在异步构建 BLAS/TLAS 时读到仍在变化的 hook 输入。
 * 这里记录的是 Minecraft 对象之外的稳定坐标键，后续真正 extraction 阶段再按这些键
 * 去拉取 chunk section 数据。</p>
 */
public record SceneUpdateBatch(
        Set<SectionKey> dirtySections,
        Set<ChunkKey> dirtyChunks,
        Set<SectionKey> removedSections,
        Set<ChunkKey> unloadedChunks,
        Map<SectionKey, SectionVoxelSnapshot> sectionSnapshots,
        boolean fullResyncRequested,
        long totalSectionDirtyMarks,
        long totalBlockMutationMarks,
        long totalChunkPacketReplacementMarks,
        long totalChunkSnapshotReplacements,
        long totalChunkUnloadMarks,
        long totalSectionSnapshotRemovals,
        long totalFullResyncRequests
) {
    public SceneUpdateBatch {
        dirtySections = Set.copyOf(Objects.requireNonNull(dirtySections, "dirtySections"));
        dirtyChunks = Set.copyOf(Objects.requireNonNull(dirtyChunks, "dirtyChunks"));
        removedSections = Set.copyOf(Objects.requireNonNull(removedSections, "removedSections"));
        unloadedChunks = Set.copyOf(Objects.requireNonNull(unloadedChunks, "unloadedChunks"));
        sectionSnapshots = Collections.unmodifiableMap(new LinkedHashMap<>(
                Objects.requireNonNull(sectionSnapshots, "sectionSnapshots")
        ));
    }

    public boolean hasChanges() {
        return fullResyncRequested
                || !dirtySections.isEmpty()
                || !dirtyChunks.isEmpty()
                || !removedSections.isEmpty()
                || !unloadedChunks.isEmpty();
    }

    public int dirtySectionCount() {
        return dirtySections.size();
    }

    public int dirtyChunkCount() {
        return dirtyChunks.size();
    }

    public int removedSectionCount() {
        return removedSections.size();
    }

    public int unloadedChunkCount() {
        return unloadedChunks.size();
    }

    public int sectionSnapshotCount() {
        return sectionSnapshots.size();
    }

    public String summary() {
        return "dirtySections=" + dirtySectionCount()
                + ", dirtyChunks=" + dirtyChunkCount()
                + ", removedSections=" + removedSectionCount()
                + ", unloadedChunks=" + unloadedChunkCount()
                + ", sectionSnapshots=" + sectionSnapshotCount()
                + ", sectionMarks=" + totalSectionDirtyMarks
                + ", blockMutations=" + totalBlockMutationMarks
                + ", chunkPackets=" + totalChunkPacketReplacementMarks
                + ", chunkSnapshots=" + totalChunkSnapshotReplacements
                + ", chunkUnloads=" + totalChunkUnloadMarks
                + ", sectionRemovals=" + totalSectionSnapshotRemovals
                + ", fullResync=" + fullResyncRequested
                + "(" + totalFullResyncRequests + ")";
    }
}
