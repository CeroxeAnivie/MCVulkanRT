package top.ceroxe.mcvulkanrt.integration.snapshot;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;

/**
 * Exact live-read adapter. All Minecraft references remain on the client thread and die at the
 * method boundary; only registry IDs, coordinates, colors, seeds and transforms reach G5.
 */
public final class MinecraftSnapshotSource implements RtSnapshotSource {
    @Override
    public void captureSection(long sectionKey, RtSectionCaptureTarget target) {
        ClientLevel level = requireLevel();
        int sectionX = SectionPos.x(sectionKey);
        int sectionY = SectionPos.y(sectionKey);
        int sectionZ = SectionPos.z(sectionKey);
        int originX = SectionPos.sectionToBlockCoord(sectionX);
        int originY = SectionPos.sectionToBlockCoord(sectionY);
        int originZ = SectionPos.sectionToBlockCoord(sectionZ);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int localZ = -1; localZ <= 16; localZ++) {
            for (int localY = -1; localY <= 16; localY++) {
                for (int localX = -1; localX <= 16; localX++) {
                    pos.set(originX + localX, originY + localY, originZ + localZ);
                    BlockState state = level.getBlockState(pos);
                    FluidState fluid = state.getFluidState();
                    target.voxel(
                            localX, localY, localZ,
                            Block.getId(state),
                            requireFluidStateId(fluid),
                            LightCoordsUtil.getLightCoords(level, pos)
                    );
                    if (localX >= 0 && localX < 16 && localY >= 0 && localY < 16
                            && localZ >= 0 && localZ < 16) {
                        target.centerVoxel(
                                localX, localY, localZ,
                                state.getSeed(pos),
                                BiomeColors.getAverageGrassColor(level, pos),
                                BiomeColors.getAverageFoliageColor(level, pos),
                                BiomeColors.getAverageDryFoliageColor(level, pos),
                                BiomeColors.getAverageWaterColor(level, pos)
                        );
                    }
                }
            }
        }

        LevelChunk chunk = level.getChunkSource().getChunk(sectionX, sectionZ, ChunkStatus.FULL, false);
        if (chunk == null) {
            throw new IllegalStateException("active Section lost its owning Chunk during capture");
        }
        for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
            BlockPos blockPos = blockEntity.getBlockPos();
            if (SectionPos.blockToSectionCoord(blockPos.getY()) == sectionY) {
                target.blockEntity(blockPos.asLong());
            }
        }
    }

    @Override
    public RtEntitySnapshotData captureEntity(int entityId) {
        ClientLevel level = requireLevel();
        Entity entity = level.getEntity(entityId);
        if (entity == null) return null;
        AABB bounds = entity.getBoundingBox();
        return new RtEntitySnapshotData(
                BuiltInRegistries.ENTITY_TYPE.getId(entity.getType()),
                entity.getUUID().getMostSignificantBits(),
                entity.getUUID().getLeastSignificantBits(),
                entity.getX(), entity.getY(), entity.getZ(),
                entity.getYRot(), entity.getXRot(),
                bounds.minX, bounds.minY, bounds.minZ,
                bounds.maxX, bounds.maxY, bounds.maxZ,
                LightCoordsUtil.getLightCoords(level, entity.blockPosition())
        );
    }

    @Override
    public RtBlockEntitySnapshotData captureBlockEntity(long blockPos) {
        ClientLevel level = requireLevel();
        BlockPos pos = BlockPos.of(blockPos);
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity == null) return null;
        return new RtBlockEntitySnapshotData(
                BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(blockEntity.getType()),
                Block.getId(blockEntity.getBlockState()),
                LightCoordsUtil.getLightCoords(level, pos)
        );
    }

    private static ClientLevel requireLevel() {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) throw new IllegalStateException("no active client level");
        return level;
    }

    private static int requireFluidStateId(FluidState state) {
        int id = Fluid.FLUID_STATE_REGISTRY.getId(state);
        if (id < 0) throw new IllegalStateException("unregistered FluidState in live Section");
        return id;
    }
}
