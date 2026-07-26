package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** Reads only the currently published client ChunkCache on the Minecraft client thread. */
final class MinecraftAuthorityWorldView implements RtAuthorityWorldView {
    @Override
    public int sectionCount(long chunkKey) {
        LevelChunk chunk = findChunk(chunkKey);
        return chunk == null ? ABSENT : chunk.getSections().length;
    }

    @Override
    public int minimumSectionY(long chunkKey) {
        LevelChunk chunk = findChunk(chunkKey);
        if (chunk == null) return ABSENT;
        LevelChunkSection[] sections = chunk.getSections();
        return sections.length == 0 ? ABSENT : chunk.getSectionYFromSectionIndex(0);
    }

    @Override
    public int sectionEmptiness(long sectionKey) {
        long chunkKey = ChunkPos.pack(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
        LevelChunk chunk = findChunk(chunkKey);
        if (chunk == null) return ABSENT;
        int index = chunk.getSectionIndexFromSectionY(SectionPos.y(sectionKey));
        LevelChunkSection[] sections = chunk.getSections();
        if (index < 0 || index >= sections.length) return ABSENT;
        return sections[index].hasOnlyAir() ? 1 : 0;
    }

    @Override
    public int blockEntityType(long blockPos) {
        long chunkKey = ChunkPos.pack(
                SectionPos.blockToSectionCoord(BlockPos.getX(blockPos)),
                SectionPos.blockToSectionCoord(BlockPos.getZ(blockPos))
        );
        LevelChunk chunk = findChunk(chunkKey);
        if (chunk == null) return ABSENT;
        BlockEntity blockEntity = chunk.getBlockEntities().get(BlockPos.of(blockPos));
        return blockEntity == null
                ? ABSENT
                : BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(blockEntity.getType());
    }

    @Override
    public int blockEntityCount(long chunkKey) {
        LevelChunk chunk = findChunk(chunkKey);
        return chunk == null ? ABSENT : chunk.getBlockEntities().size();
    }

    @Override
    public void forEachBlockEntity(long chunkKey, BlockEntityConsumer consumer) {
        LevelChunk chunk = findChunk(chunkKey);
        if (chunk == null) return;
        for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
            consumer.accept(
                    blockEntity.getBlockPos().asLong(),
                    BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(blockEntity.getType())
            );
        }
    }

    private static LevelChunk findChunk(long chunkKey) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return null;
        return level.getChunkSource().getChunk(
                ChunkPos.getX(chunkKey),
                ChunkPos.getZ(chunkKey),
                ChunkStatus.FULL,
                false
        );
    }
}
