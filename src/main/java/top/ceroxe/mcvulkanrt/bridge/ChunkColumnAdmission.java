package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Separates Minecraft chunk residency from RT foreground admission.
 *
 * <p>A client chunk packet only proves that a column is resident in
 * {@code ClientChunkCache}; it does not prove that vanilla considers the column
 * render-relevant. Mirroring UE5 GPUScene ownership, persistent RT source data is
 * admitted from the authoritative relevance set and then updated by stable key.
 * A one-column camera neighborhood covers the short interval before
 * {@code visibleSections()} publishes its first occlusion result.</p>
 */
final class ChunkColumnAdmission {
    private static final int CAMERA_BOOTSTRAP_RADIUS_CHUNKS = 1;

    private ChunkColumnAdmission() {
    }

    static boolean admitsPacket(
            ChunkKey chunkKey,
            Set<ChunkKey> visibleChunkKeys,
            RendererFrameState frameState
    ) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        Objects.requireNonNull(visibleChunkKeys, "visibleChunkKeys");
        if (visibleChunkKeys.contains(chunkKey)) {
            return true;
        }
        if (frameState == null || !frameState.valid()) {
            return false;
        }
        int cameraChunkX = blockToChunkCoord(frameState.cameraX());
        int cameraChunkZ = blockToChunkCoord(frameState.cameraZ());
        return Math.abs((long) chunkKey.x() - cameraChunkX) <= CAMERA_BOOTSTRAP_RADIUS_CHUNKS
                && Math.abs((long) chunkKey.z() - cameraChunkZ) <= CAMERA_BOOTSTRAP_RADIUS_CHUNKS;
    }

    static boolean withinResidentDistance(
            ChunkKey chunkKey,
            RendererFrameState frameState,
            int renderDistanceChunks
    ) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        if (renderDistanceChunks <= 0) {
            throw new IllegalArgumentException("renderDistanceChunks must be positive");
        }
        if (frameState == null || !frameState.valid()) {
            return false;
        }
        int cameraChunkX = blockToChunkCoord(frameState.cameraX());
        int cameraChunkZ = blockToChunkCoord(frameState.cameraZ());
        return Math.abs((long) chunkKey.x() - cameraChunkX) <= renderDistanceChunks
                && Math.abs((long) chunkKey.z() - cameraChunkZ) <= renderDistanceChunks;
    }

    static Set<ChunkKey> visibleColumns(Set<SectionKey> visibleSectionKeys) {
        Objects.requireNonNull(visibleSectionKeys, "visibleSectionKeys");
        LinkedHashSet<ChunkKey> columns = new LinkedHashSet<>();
        for (SectionKey sectionKey : visibleSectionKeys) {
            columns.add(sectionKey.chunkKey());
        }
        return Set.copyOf(columns);
    }

    static Set<ChunkKey> enteredColumns(
            Set<ChunkKey> previousVisibleChunkKeys,
            Set<ChunkKey> nextVisibleChunkKeys
    ) {
        Objects.requireNonNull(previousVisibleChunkKeys, "previousVisibleChunkKeys");
        Objects.requireNonNull(nextVisibleChunkKeys, "nextVisibleChunkKeys");
        if (nextVisibleChunkKeys.isEmpty() || previousVisibleChunkKeys.containsAll(nextVisibleChunkKeys)) {
            return Set.of();
        }
        LinkedHashSet<ChunkKey> enteredColumns = new LinkedHashSet<>(nextVisibleChunkKeys);
        enteredColumns.removeAll(previousVisibleChunkKeys);
        return Set.copyOf(enteredColumns);
    }

    private static int blockToChunkCoord(double blockCoordinate) {
        return Math.floorDiv((int) Math.floor(blockCoordinate), 16);
    }
}
