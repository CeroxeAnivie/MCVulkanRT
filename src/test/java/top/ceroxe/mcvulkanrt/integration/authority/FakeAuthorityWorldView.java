package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

import java.util.HashMap;
import java.util.Map;

/** Mutable client-thread oracle used to assert final-state convergence. */
final class FakeAuthorityWorldView implements RtAuthorityWorldView {
    private final Map<Long, ChunkState> chunks = new HashMap<>();

    void putChunk(long chunkKey, int minimumSectionY, int sectionCount) {
        chunks.computeIfAbsent(
                chunkKey,
                ignored -> new ChunkState(minimumSectionY, sectionCount)
        );
    }

    void removeChunk(long chunkKey) {
        chunks.remove(chunkKey);
    }

    void setSectionEmpty(long sectionKey, boolean empty) {
        ChunkState chunk = requiredChunk(ChunkPos.pack(SectionPos.x(sectionKey), SectionPos.z(sectionKey)));
        int index = SectionPos.y(sectionKey) - chunk.minimumSectionY;
        if (index < 0 || index >= chunk.sectionCount) throw new IllegalArgumentException("section outside chunk");
        chunk.empty[index] = empty;
    }

    void putBlockEntity(long blockPos, int typeId) {
        requiredChunk(chunkKey(blockPos)).blockEntities.put(blockPos, typeId);
    }

    void removeBlockEntity(long blockPos) {
        ChunkState chunk = chunks.get(chunkKey(blockPos));
        if (chunk != null) chunk.blockEntities.remove(blockPos);
    }

    boolean containsChunk(long chunkKey) {
        return chunks.containsKey(chunkKey);
    }

    int chunkCount() {
        return chunks.size();
    }

    @Override
    public int sectionCount(long chunkKey) {
        ChunkState chunk = chunks.get(chunkKey);
        return chunk == null ? ABSENT : chunk.sectionCount;
    }

    @Override
    public int minimumSectionY(long chunkKey) {
        ChunkState chunk = chunks.get(chunkKey);
        return chunk == null ? ABSENT : chunk.minimumSectionY;
    }

    @Override
    public int sectionEmptiness(long sectionKey) {
        ChunkState chunk = chunks.get(ChunkPos.pack(SectionPos.x(sectionKey), SectionPos.z(sectionKey)));
        if (chunk == null) return ABSENT;
        int index = SectionPos.y(sectionKey) - chunk.minimumSectionY;
        if (index < 0 || index >= chunk.sectionCount) return ABSENT;
        return chunk.empty[index] ? 1 : 0;
    }

    @Override
    public int blockEntityType(long blockPos) {
        ChunkState chunk = chunks.get(chunkKey(blockPos));
        if (chunk == null) return ABSENT;
        return chunk.blockEntities.getOrDefault(blockPos, ABSENT);
    }

    @Override
    public int blockEntityCount(long chunkKey) {
        ChunkState chunk = chunks.get(chunkKey);
        return chunk == null ? ABSENT : chunk.blockEntities.size();
    }

    @Override
    public void forEachBlockEntity(long chunkKey, BlockEntityConsumer consumer) {
        ChunkState chunk = chunks.get(chunkKey);
        if (chunk == null) return;
        chunk.blockEntities.forEach((position, type) -> consumer.accept(position, type));
    }

    private ChunkState requiredChunk(long chunkKey) {
        ChunkState chunk = chunks.get(chunkKey);
        if (chunk == null) throw new IllegalStateException("missing fake chunk " + chunkKey);
        return chunk;
    }

    private static long chunkKey(long blockPos) {
        return ChunkPos.pack(
                SectionPos.blockToSectionCoord(BlockPos.getX(blockPos)),
                SectionPos.blockToSectionCoord(BlockPos.getZ(blockPos))
        );
    }

    private static final class ChunkState {
        final int minimumSectionY;
        final int sectionCount;
        final boolean[] empty;
        final Map<Long, Integer> blockEntities = new HashMap<>();

        ChunkState(int minimumSectionY, int sectionCount) {
            this.minimumSectionY = minimumSectionY;
            this.sectionCount = sectionCount;
            this.empty = new boolean[sectionCount];
            java.util.Arrays.fill(empty, true);
        }
    }
}
