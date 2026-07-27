package top.ceroxe.mcvulkanrt.integration.snapshot;

import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetRequirementEvaluator;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetRequirements;

import java.util.Iterator;

/**
 * Exact live-read adapter. All Minecraft references remain on the client thread and die at the
 * method boundary; only registry IDs, coordinates, colors, seeds and transforms reach G5.
 */
public final class MinecraftSnapshotSource implements RtSnapshotSource {
    private final RtSectionAssetRequirementEvaluator requirementEvaluator =
            new RtSectionAssetRequirementEvaluator();

    @Override
    public RtSectionCaptureAdmission preflightSection(
            long sectionKey,
            RtAssetResourceGeneration assetResources
    ) {
        try {
            if (assetResources == null || !assetResources.available()) {
                return RtSectionCaptureAdmission.BLOCKED_RESOURCE_GENERATION;
            }
            long blockX = Math.multiplyExact((long) SectionPos.x(sectionKey), 16L);
            long blockY = Math.multiplyExact((long) SectionPos.y(sectionKey), 16L);
            long blockZ = Math.multiplyExact((long) SectionPos.z(sectionKey), 16L);
            if ((long) (float) blockX != blockX || (long) (float) blockY != blockY
                    || (long) (float) blockZ != blockZ) {
                return RtSectionCaptureAdmission.BLOCKED_ORIGIN_PRECISION;
            }

            ClientLevel level = requireLevel();
            LevelChunk chunk = owningChunk(level, SectionPos.x(sectionKey), SectionPos.z(sectionKey));
            if (chunk == null) return RtSectionCaptureAdmission.NOT_READY;
            int sectionIndex = chunk.getSectionIndexFromSectionY(SectionPos.y(sectionKey));
            LevelChunkSection[] sections = chunk.getSections();
            if (sectionIndex < 0 || sectionIndex >= sections.length) {
                return RtSectionCaptureAdmission.INVALID_SOURCE;
            }
            LevelChunkSection section = sections[sectionIndex];
            if (section.hasOnlyAir()) return RtSectionCaptureAdmission.CAPTURE_REQUIRED;
            if (section.hasFluid()) return RtSectionCaptureAdmission.BLOCKED_FLUID_ASSETS;

            if (section.maybeHas(state -> {
                if (state.isAir() || state.getRenderShape() != RenderShape.MODEL) return false;
                int required = assetResources.requiredRequirements(Block.getId(state));
                return RtSectionAssetRequirements.requiresAmbientOcclusion(required);
            })) {
                return RtSectionCaptureAdmission.BLOCKED_AMBIENT_OCCLUSION;
            }
            if (section.maybeHas(state -> {
                if (state.isAir() || state.getRenderShape() != RenderShape.MODEL) return false;
                int required = assetResources.requiredRequirements(Block.getId(state));
                return RtSectionAssetRequirements.requiresAnimationClock(required);
            })) {
                return RtSectionCaptureAdmission.BLOCKED_ANIMATION_CLOCK;
            }

            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            int originX = SectionPos.sectionToBlockCoord(SectionPos.x(sectionKey));
            int originY = SectionPos.sectionToBlockCoord(SectionPos.y(sectionKey));
            int originZ = SectionPos.sectionToBlockCoord(SectionPos.z(sectionKey));
            for (int z = 0; z < 16; z++) {
                for (int y = 0; y < 16; y++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState state = section.getBlockState(x, y, z);
                        if (state.isAir() || state.getRenderShape() != RenderShape.MODEL) continue;
                        int stateId = Block.getId(state);
                        int possible = assetResources.possibleRequirements(stateId);
                        if (possible == 0) continue;
                        pos.set(originX + x, originY + y, originZ + z);
                        int selected = requirementEvaluator.selectedRequirements(
                                assetResources, stateId, modelSeed(state, pos)
                        );
                        if (RtSectionAssetRequirements.requiresAmbientOcclusion(selected)) {
                            return RtSectionCaptureAdmission.BLOCKED_AMBIENT_OCCLUSION;
                        }
                        if (RtSectionAssetRequirements.requiresAnimationClock(selected)) {
                            return RtSectionCaptureAdmission.BLOCKED_ANIMATION_CLOCK;
                        }
                    }
                }
            }
            return RtSectionCaptureAdmission.CAPTURE_REQUIRED;
        } catch (RtSnapshotSourceException classified) {
            return RtSectionCaptureAdmission.SOURCE_FAILURE;
        } catch (IllegalArgumentException | IllegalStateException invalidSource) {
            return RtSectionCaptureAdmission.INVALID_SOURCE;
        } catch (RuntimeException sourceFailure) {
            return RtSectionCaptureAdmission.SOURCE_FAILURE;
        }
    }

    @Override
    public void captureSection(
            long sectionKey,
            RtAssetResourceGeneration assetResources,
            RtSectionCaptureTarget target
    ) {
        ClientLevel level = requireLevel();
        if (assetResources == null) throw new NullPointerException("assetResources");
        int sectionX = SectionPos.x(sectionKey);
        int sectionY = SectionPos.y(sectionKey);
        int sectionZ = SectionPos.z(sectionKey);
        int originX = SectionPos.sectionToBlockCoord(sectionX);
        int originY = SectionPos.sectionToBlockCoord(sectionY);
        int originZ = SectionPos.sectionToBlockCoord(sectionZ);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        BlockColors blockColors = blockColors();

        LevelChunk chunk = owningChunk(level, sectionX, sectionZ);
        if (chunk == null) {
            throw sourceFailure(
                    RtSnapshotFailureStage.CHUNK_OWNER,
                    new IllegalStateException("active Section lost its owning Chunk during capture")
            );
        }
        int sectionIndex = chunk.getSectionIndexFromSectionY(sectionY);
        LevelChunkSection[] sections = chunk.getSections();
        if (sectionIndex < 0 || sectionIndex >= sections.length) {
            throw sourceFailure(
                    RtSnapshotFailureStage.CHUNK_OWNER,
                    new IllegalStateException("active Section is outside its owning Chunk")
            );
        }
        if (sections[sectionIndex].hasOnlyAir()) {
            target.emptySection();
            return;
        }

        for (int localZ = -1; localZ <= 16; localZ++) {
            for (int localY = -1; localY <= 16; localY++) {
                for (int localX = -1; localX <= 16; localX++) {
                    pos.set(originX + localX, originY + localY, originZ + localZ);
                    BlockState state = blockState(level, pos);
                    FluidState fluid = fluidState(state);
                    int packedLight = packedLight(level, pos);
                    int stateId = Block.getId(state);
                    target.voxel(
                            localX, localY, localZ,
                            stateId,
                            requireFluidStateId(fluid),
                            packedLight
                    );
                    if (localX >= 0 && localX < 16 && localY >= 0 && localY < 16
                            && localZ >= 0 && localZ < 16) {
                        long modelSeed = modelSeed(state, pos);
                        target.centerVoxel(localX, localY, localZ, modelSeed);
                        int tintCount = assetResources.tintIndexCount(stateId);
                        int modelTint0 = tintCount > 0
                                ? modelTint(assetResources, blockColors, state, stateId, level, pos, 0) : 0;
                        int modelTint1 = tintCount > 1
                                ? modelTint(assetResources, blockColors, state, stateId, level, pos, 1) : 0;
                        int modelTint2 = tintCount > 2
                                ? modelTint(assetResources, blockColors, state, stateId, level, pos, 2) : 0;
                        int modelTint3 = tintCount > 3
                                ? modelTint(assetResources, blockColors, state, stateId, level, pos, 3) : 0;
                        target.modelTints(
                                localX, localY, localZ, tintCount,
                                modelTint0, modelTint1, modelTint2, modelTint3
                        );
                    }
                }
            }
        }

        Iterator<BlockEntity> blockEntities = blockEntities(chunk);
        while (hasNext(blockEntities)) {
            BlockEntity blockEntity = next(blockEntities);
            BlockPos blockPos = blockEntityPosition(blockEntity);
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
        try {
            Minecraft minecraft = Minecraft.getInstance();
            ClientLevel level = minecraft.level;
            if (level == null) throw new IllegalStateException("no active client level");
            return level;
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.LEVEL, failure);
        }
    }

    private static int requireFluidStateId(FluidState state) {
        try {
            int id = Fluid.FLUID_STATE_REGISTRY.getId(state);
            if (id < 0) throw new IllegalStateException("unregistered FluidState in live Section");
            return id;
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.VOXEL_STATE, failure);
        }
    }

    private static int modelTint(
            RtAssetResourceGeneration assetResources,
            BlockColors blockColors,
            BlockState state,
            int stateId,
            ClientLevel level,
            BlockPos pos,
            int offset
    ) {
        try {
            int tintIndex = assetResources.tintIndex(stateId, offset);
            BlockTintSource source = blockColors.getTintSource(state, tintIndex);
            int argb = source == null ? -1 : source.colorInWorld(state, level, pos);
            return rgb24(argb);
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.MODEL_TINT, failure);
        }
    }

    private static BlockColors blockColors() {
        try {
            return Minecraft.getInstance().getBlockColors();
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.MODEL_TINT, failure);
        }
    }

    private static BlockState blockState(ClientLevel level, BlockPos pos) {
        try {
            return level.getBlockState(pos);
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.VOXEL_STATE, failure);
        }
    }

    private static FluidState fluidState(BlockState state) {
        try {
            return state.getFluidState();
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.VOXEL_STATE, failure);
        }
    }

    private static long modelSeed(BlockState state, BlockPos pos) {
        try {
            return state.getSeed(pos);
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.VOXEL_STATE, failure);
        }
    }

    private static int packedLight(ClientLevel level, BlockPos pos) {
        try {
            return LightCoordsUtil.getLightCoords(level, pos);
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.LIGHT, failure);
        }
    }

    /**
     * Minecraft tint sources return packed ARGB, while the immutable G5 payload deliberately
     * stores RGB24 because opacity is a material property, not a vertex tint channel. Normalize
     * at the live-source boundary so the downstream writer remains a corruption detector.
     */
    static int rgb24(int argb) {
        return argb & 0x00ff_ffff;
    }

    private static LevelChunk owningChunk(ClientLevel level, int sectionX, int sectionZ) {
        try {
            return level.getChunkSource().getChunk(sectionX, sectionZ, ChunkStatus.FULL, false);
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.CHUNK_OWNER, failure);
        }
    }

    private static Iterator<BlockEntity> blockEntities(LevelChunk chunk) {
        try {
            return chunk.getBlockEntities().values().iterator();
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.BLOCK_ENTITY, failure);
        }
    }

    private static boolean hasNext(Iterator<BlockEntity> blockEntities) {
        try {
            return blockEntities.hasNext();
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.BLOCK_ENTITY, failure);
        }
    }

    private static BlockEntity next(Iterator<BlockEntity> blockEntities) {
        try {
            return blockEntities.next();
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.BLOCK_ENTITY, failure);
        }
    }

    private static BlockPos blockEntityPosition(BlockEntity blockEntity) {
        try {
            return blockEntity.getBlockPos();
        } catch (RuntimeException failure) {
            throw sourceFailure(RtSnapshotFailureStage.BLOCK_ENTITY, failure);
        }
    }

    private static RtSnapshotSourceException sourceFailure(
            RtSnapshotFailureStage stage,
            RuntimeException failure
    ) {
        if (failure instanceof RtSnapshotSourceException classified) return classified;
        return new RtSnapshotSourceException(stage, failure);
    }
}
