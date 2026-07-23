package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionBoundarySnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

/** Extracts only the one-voxel geometry shell and sparse two-voxel AO/light shell. */
final class McSectionBoundaryExtractor {
    private McSectionBoundaryExtractor() {
    }

    static SectionBoundarySnapshot extract(
            McSectionSnapshotSource source,
            McFluidFamilyIds familyIds,
            McSectionSnapshotDiagnostics.Accumulator diagnostics,
            McSectionSnapshotScratch scratch
    ) {
        SectionKey key = source.key();
        BlockAndTintGetter region = source.region();
        SectionBoundarySnapshot.Builder boundary = scratch.boundary;
        boundary.reset();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int originX = key.x() << 4;
        int originY = key.y() << 4;
        int originZ = key.z() << 4;

        for (int y = -2; y <= SectionVoxelSnapshot.SECTION_SIZE + 1; y++) {
            for (int z = -2; z <= SectionVoxelSnapshot.SECTION_SIZE + 1; z++) {
                for (int x = -2; x <= SectionVoxelSnapshot.SECTION_SIZE + 1; x++) {
                    boolean lightCoordinate = SectionBoundarySnapshot.containsLightCoordinate(x, y, z);
                    boolean geometryCoordinate = SectionBoundarySnapshot.containsGeometryCoordinate(x, y, z);
                    if (!lightCoordinate && !geometryCoordinate) {
                        continue;
                    }
                    pos.set(originX + x, originY + y, originZ + z);
                    BlockState state = readBlockState(source, pos);
                    McBlockMaterialFacts block = state.isAir()
                            ? McBlockMaterialFacts.air()
                            : captureBlock(source, state, pos);

                    if (lightCoordinate) {
                        int light = sampleLight(source, pos);
                        diagnostics.observeLight(light);
                        int index = SectionBoundarySnapshot.lightSampleIndex(x, y, z);
                        boundary.setPackedMapColor(index, SectionVoxelSnapshot.packMapColorAndLight(
                                block.mapColorRgb(),
                                light >>> McSectionLightSnapshot.SKY_SHIFT & 0x0F,
                                light & McSectionLightSnapshot.BLOCK_MASK
                        ));
                        boundary.setLightEmission(index, block.lightEmission());
                        boundary.setLightMaterialFlags(index, block.materialFlags());
                        boundary.setShadeBrightness(index, block.shadeBrightness());
                    }
                    if (geometryCoordinate) {
                        McFluidFacts fluid = state.isAir()
                                ? McFluidFacts.empty()
                                : captureFluid(
                                source, readFluidState(source, state, pos), familyIds, pos
                        );
                        int index = SectionBoundarySnapshot.geometrySampleIndex(x, y, z);
                        boundary.setVoxelStateId(index, block.blockStateId());
                        boundary.setFluidVoxelStateId(index, fluid.blockStateId());
                        boundary.setFluidTypeId(index, fluid.familyId());
                        boundary.setFluidAmount(index, fluid.amount());
                        boundary.setGeometryMaterialFlags(index, block.materialFlags());
                    }
                }
            }
        }
        return boundary.build();
    }

    private static BlockState readBlockState(McSectionSnapshotSource source, BlockPos pos) {
        try {
            return source.region().getBlockState(pos);
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.BOUNDARY_SOURCE_READ, pos, failure);
        }
    }

    private static int sampleLight(McSectionSnapshotSource source, BlockPos pos) {
        try {
            return source.light().sample(source.region(), pos);
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.BOUNDARY_LIGHT, pos, failure);
        }
    }

    private static FluidState readFluidState(
            McSectionSnapshotSource source,
            BlockState state,
            BlockPos pos
    ) {
        try {
            return state.getFluidState();
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.BOUNDARY_SOURCE_READ, pos, failure);
        }
    }

    private static McBlockMaterialFacts captureBlock(
            McSectionSnapshotSource source,
            BlockState state,
            BlockPos pos
    ) {
        try {
            return McBlockMaterialFacts.capture(state, source.region(), pos);
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.BOUNDARY_MATERIAL, pos, failure);
        }
    }

    private static McFluidFacts captureFluid(
            McSectionSnapshotSource source,
            FluidState state,
            McFluidFamilyIds familyIds,
            BlockPos pos
    ) {
        try {
            return McFluidFacts.capture(state, familyIds);
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.BOUNDARY_FLUID, pos, failure);
        }
    }

    private static McSectionSnapshotException failure(
            McSectionSnapshotSource source,
            McSectionSnapshotStage stage,
            BlockPos pos,
            Throwable cause
    ) {
        return new McSectionSnapshotException(
                stage, source.key(), pos.getX(), pos.getY(), pos.getZ(), cause
        );
    }
}
