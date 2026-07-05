package top.ceroxe.mcvulkanrt.renderer.scene;

import java.util.Objects;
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
        Map<SectionKey, SectionVoxelSnapshot> sectionSnapshots,
        boolean fullResyncRequested,
        long totalSectionDirtyMarks,
        long totalBlockMutationMarks,
        long totalChunkPacketReplacementMarks,
        long totalChunkSnapshotReplacements,
        long totalFullResyncRequests
) {
    public SceneUpdateBatch {
        dirtySections = Set.copyOf(Objects.requireNonNull(dirtySections, "dirtySections"));
        dirtyChunks = Set.copyOf(Objects.requireNonNull(dirtyChunks, "dirtyChunks"));
        sectionSnapshots = Map.copyOf(Objects.requireNonNull(sectionSnapshots, "sectionSnapshots"));
    }

    public boolean hasChanges() {
        return fullResyncRequested || !dirtySections.isEmpty() || !dirtyChunks.isEmpty();
    }

    public int dirtySectionCount() {
        return dirtySections.size();
    }

    public int dirtyChunkCount() {
        return dirtyChunks.size();
    }

    public int sectionSnapshotCount() {
        return sectionSnapshots.size();
    }

    public String summary() {
        return "dirtySections=" + dirtySectionCount()
                + ", dirtyChunks=" + dirtyChunkCount()
                + ", sectionSnapshots=" + sectionSnapshotCount()
                + ", sectionMarks=" + totalSectionDirtyMarks
                + ", blockMutations=" + totalBlockMutationMarks
                + ", chunkPackets=" + totalChunkPacketReplacementMarks
                + ", chunkSnapshots=" + totalChunkSnapshotReplacements
                + ", fullResync=" + fullResyncRequested
                + "(" + totalFullResyncRequests + ")";
    }
}
