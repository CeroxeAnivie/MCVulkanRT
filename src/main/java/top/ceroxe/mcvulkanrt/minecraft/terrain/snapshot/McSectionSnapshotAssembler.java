package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.material.FluidState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionBoundarySnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Objects;

/**
 * Stateless orchestration of one exact CFR source generation into renderer-owned facts.
 * Scheduling, ticket validation, retry, and publication deliberately live elsewhere.
 */
public final class McSectionSnapshotAssembler {
    private final McFluidFamilyIds fluidFamilyIds = new McFluidFamilyIds();
    private final ThreadLocal<McSectionSnapshotScratch> scratch =
            ThreadLocal.withInitial(McSectionSnapshotScratch::new);

    public McSectionSnapshotCompilation compile(McSectionSnapshotSource source) {
        Objects.requireNonNull(source, "source");
        McSectionSnapshotScratch staging = scratch.get();
        McSectionSnapshotDiagnostics.Accumulator diagnostics =
                new McSectionSnapshotDiagnostics.Accumulator();
        SectionKey key = source.key();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int originX = key.x() << 4;
        int originY = key.y() << 4;
        int originZ = key.z() << 4;
        boolean onlyAir = true;
        boolean hasFluid = false;

        for (int y = 0; y < SectionVoxelSnapshot.SECTION_SIZE; y++) {
            for (int z = 0; z < SectionVoxelSnapshot.SECTION_SIZE; z++) {
                for (int x = 0; x < SectionVoxelSnapshot.SECTION_SIZE; x++) {
                    int index = SectionVoxelSnapshot.localBlockIndex(x, y, z);
                    pos.set(originX + x, originY + y, originZ + z);
                    BlockState state = readBlockState(source, pos);
                    boolean air = state.isAir();
                    McBlockMaterialFacts block = air
                            ? McBlockMaterialFacts.air()
                            : captureBlock(source, state, pos);
                    // CFR SectionCompiler enters ModelBlockRenderer only for MODEL
                    // states. Tint sources are therefore not queried for block entities
                    // or invisible host blocks; fluid tint remains a separate path below.
                    McBlockTintFacts tint = air || state.getRenderShape() != RenderShape.MODEL
                            ? McBlockTintFacts.none()
                            : captureTint(source, state, pos);
                    FluidState fluidState = air ? null : readFluidState(source, state, pos);
                    McFluidFacts fluid = air
                            ? McFluidFacts.empty()
                            : captureFluid(source, fluidState, pos);
                    int light = sampleLight(source, pos);
                    diagnostics.observeLight(light);
                    int sky = light >>> McSectionLightSnapshot.SKY_SHIFT & 0x0F;
                    int blockLight = light & McSectionLightSnapshot.BLOCK_MASK;

                    staging.blockStateIds[index] = block.blockStateId();
                    staging.fluidStateIds[index] = fluid.blockStateId();
                    staging.fluidFamilyIds[index] = fluid.familyId();
                    staging.fluidAmounts[index] = fluid.amount();
                    staging.mapColors[index] = SectionVoxelSnapshot.packMapColorAndLight(
                            block.mapColorRgb(), sky, blockLight
                    );
                    staging.tint0[index] = tint.layer0();
                    staging.tint1[index] = tint.layer1();
                    staging.tint2[index] = tint.layer2();
                    staging.tint3[index] = tint.layer3();
                    staging.lightEmissions[index] = block.lightEmission();
                    staging.materialFlags[index] = block.materialFlags();
                    staging.shadeBrightness[index] = block.shadeBrightness();

                    if (fluid.present()) {
                        McFluidSurfaceFacts surface = captureFluidSurface(source, fluidState, state, pos);
                        staging.fluidFlowX[index] = surface.flowX();
                        staging.fluidFlowZ[index] = surface.flowZ();
                        staging.fluidColors[index] = SectionVoxelSnapshot.packMapColorAndLight(
                                surface.tintRgb(), sky, blockLight
                        );
                        diagnostics.observeFluid();
                        hasFluid = true;
                    } else {
                        staging.fluidFlowX[index] = 0;
                        staging.fluidFlowZ[index] = 0;
                        staging.fluidColors[index] = SectionVoxelSnapshot.NO_MAP_COLOR;
                    }
                    onlyAir &= (block.materialFlags() & SectionVoxelSnapshot.FLAG_AIR) != 0;
                }
            }
        }

        try {
            SectionBoundarySnapshot boundary = McSectionBoundaryExtractor.extract(
                    source, fluidFamilyIds, diagnostics, staging
            );
            SectionVoxelSnapshot snapshot = new SectionVoxelSnapshot(
                    key,
                    staging.blockStateIds,
                    staging.fluidStateIds,
                    staging.fluidFamilyIds,
                    staging.fluidAmounts,
                    staging.fluidFlowX,
                    staging.fluidFlowZ,
                    staging.mapColors,
                    staging.tint0,
                    staging.tint1,
                    staging.tint2,
                    staging.tint3,
                    staging.fluidColors,
                    staging.lightEmissions,
                    staging.materialFlags,
                    staging.shadeBrightness,
                    onlyAir,
                    hasFluid,
                    boundary
            );
            return new McSectionSnapshotCompilation(snapshot, diagnostics.finish(source.light()));
        } catch (McSectionSnapshotException failure) {
            throw failure;
        } catch (RuntimeException | LinkageError failure) {
            throw new McSectionSnapshotException(
                    McSectionSnapshotStage.ASSEMBLY, key, originX, originY, originZ, failure
            );
        }
    }

    private BlockState readBlockState(McSectionSnapshotSource source, BlockPos pos) {
        try {
            return source.region().getBlockState(pos);
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.CENTER_SOURCE_READ, pos, failure);
        }
    }

    private FluidState readFluidState(
            McSectionSnapshotSource source,
            BlockState state,
            BlockPos pos
    ) {
        try {
            return state.getFluidState();
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.CENTER_SOURCE_READ, pos, failure);
        }
    }

    private int sampleLight(McSectionSnapshotSource source, BlockPos pos) {
        try {
            return source.light().sample(source.region(), pos);
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.CENTER_LIGHT, pos, failure);
        }
    }

    private McBlockMaterialFacts captureBlock(
            McSectionSnapshotSource source,
            BlockState state,
            BlockPos pos
    ) {
        try {
            return McBlockMaterialFacts.capture(state, source.region(), pos);
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.CENTER_MATERIAL, pos, failure);
        }
    }

    private McBlockTintFacts captureTint(
            McSectionSnapshotSource source,
            BlockState state,
            BlockPos pos
    ) {
        try {
            return McBlockTintFacts.capture(state, source.region(), pos, source.blockColors());
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.CENTER_MATERIAL, pos, failure);
        }
    }

    private McFluidFacts captureFluid(
            McSectionSnapshotSource source,
            FluidState state,
            BlockPos pos
    ) {
        try {
            return McFluidFacts.capture(state, fluidFamilyIds);
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.CENTER_FLUID, pos, failure);
        }
    }

    private McFluidSurfaceFacts captureFluidSurface(
            McSectionSnapshotSource source,
            FluidState fluid,
            BlockState host,
            BlockPos pos
    ) {
        try {
            return McFluidSurfaceFacts.capture(
                    fluid, host, source.region(), pos, source.fluidModels()
            );
        } catch (RuntimeException | LinkageError failure) {
            throw failure(source, McSectionSnapshotStage.CENTER_FLUID, pos, failure);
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
