package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Mechanical checks for the conservative vanilla-AO light dependency domain. */
public final class ChunkSectionExtractorSelfTest {
    private ChunkSectionExtractorSelfTest() {
    }

    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        emptySectionRetainsTwoLayerNeighborShell();
        visibleCenterRetainsRadiusTwoDependencyCube();
        fluidCenterRetainsRadiusTwoDependencyCube();
        rejectsMalformedStateArrays();
        uniformTintCaptureStaysScalar();
        variedTintCaptureExpandsWithoutLosingValues();
        tintCaptureRejectsIncompleteOrOutOfOrderWrites();
        allocationFreeFluidFlowMatchesVanilla();
        System.out.println("ChunkSectionExtractorSelfTest passed");
    }

    private static void emptySectionRetainsTwoLayerNeighborShell() {
        boolean[] mask = ChunkSectionExtractor.buildLightingDependencyMask(filled(Blocks.AIR.defaultBlockState()));
        require(mask[index(0, 8, 8)], "outer boundary must remain available to neighbor-section AO");
        require(mask[index(1, 8, 8)], "second boundary layer must remain available to neighbor-section AO");
        require(!mask[index(2, 8, 8)], "third layer of an empty section is outside every neighbor AO sample");
        require(!mask[index(8, 8, 8)], "empty section interior must not issue unused light-engine reads");
    }

    private static void visibleCenterRetainsRadiusTwoDependencyCube() {
        BlockState[] states = filled(Blocks.AIR.defaultBlockState());
        states[index(8, 8, 8)] = Blocks.STONE.defaultBlockState();
        boolean[] mask = ChunkSectionExtractor.buildLightingDependencyMask(states);
        require(mask[index(6, 6, 6)], "AO dependency cube must include the negative radius-two corner");
        require(mask[index(10, 10, 10)], "AO dependency cube must include the positive radius-two corner");
        require(!mask[index(5, 8, 8)], "interior positions beyond radius two must remain sparse");
    }

    private static void fluidCenterRetainsRadiusTwoDependencyCube() {
        BlockState[] states = filled(Blocks.AIR.defaultBlockState());
        states[index(8, 8, 8)] = Blocks.WATER.defaultBlockState();
        boolean[] mask = ChunkSectionExtractor.buildLightingDependencyMask(states);
        require(mask[index(8, 10, 8)], "fluid light max(self, above) must remain inside the dependency domain");
        require(!mask[index(8, 11, 8)], "fluid dependency must not expand beyond the conservative radius");
    }

    private static void rejectsMalformedStateArrays() {
        expectFailure(() -> ChunkSectionExtractor.buildLightingDependencyMask(new BlockState[1]));
        BlockState[] states = filled(Blocks.AIR.defaultBlockState());
        states[index(8, 8, 8)] = null;
        expectFailure(() -> ChunkSectionExtractor.buildLightingDependencyMask(states));
    }

    private static void uniformTintCaptureStaysScalar() {
        ChunkSectionExtractor.TintLayerCapture capture = new ChunkSectionExtractor.TintLayerCapture();
        for (int index = 0; index < SectionVoxelSnapshot.BLOCKS_PER_SECTION; index++) {
            capture.set(index, 0x12_3456);
        }
        int[] values = capture.values();
        require(values.length == 1, "uniform tint capture must retain the scalar snapshot representation");
        require(values[0] == 0x12_3456, "uniform tint capture must preserve its RGB24 value");
    }

    private static void variedTintCaptureExpandsWithoutLosingValues() {
        int changedIndex = SectionVoxelSnapshot.BLOCKS_PER_SECTION / 2;
        ChunkSectionExtractor.TintLayerCapture capture = new ChunkSectionExtractor.TintLayerCapture();
        for (int index = 0; index < SectionVoxelSnapshot.BLOCKS_PER_SECTION; index++) {
            int color = index == changedIndex ? 0xAB_CDEF : SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR;
            capture.set(index, color);
        }
        int[] values = capture.values();
        require(values.length == SectionVoxelSnapshot.BLOCKS_PER_SECTION,
                "a varied tint layer must expand to the dense snapshot representation");
        require(values[changedIndex - 1] == SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                "dense expansion must preserve values written before the transition");
        require(values[changedIndex] == 0xAB_CDEF, "dense expansion must retain the tint that caused it");
        require(values[changedIndex + 1] == SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR,
                "dense expansion must preserve values written after the transition");
    }

    private static void tintCaptureRejectsIncompleteOrOutOfOrderWrites() {
        ChunkSectionExtractor.TintLayerCapture incomplete = new ChunkSectionExtractor.TintLayerCapture();
        incomplete.set(0, SectionVoxelSnapshot.NO_BLOCK_TINT_LAYER_COLOR);
        expectFailure(incomplete::values);

        ChunkSectionExtractor.TintLayerCapture outOfOrder = new ChunkSectionExtractor.TintLayerCapture();
        expectFailure(() -> outOfOrder.set(1, 0xFF_FFFF));
    }

    private static void allocationFreeFluidFlowMatchesVanilla() {
        BlockPos center = BlockPos.ZERO;
        FluidState water = Blocks.WATER.defaultBlockState().getFluidState();

        Map<Long, BlockState> horizontalStates = new HashMap<>();
        horizontalStates.put(BlockPos.asLong(1, -1, 0), Blocks.WATER.defaultBlockState());
        requirePackedFlowMatchesVanilla(water, fluidGetter(horizontalStates), center, "horizontal flow");

        Map<Long, BlockState> fallingStates = new HashMap<>();
        fallingStates.put(BlockPos.asLong(0, -1, -1), Blocks.WATER.defaultBlockState());
        fallingStates.put(BlockPos.asLong(1, 0, 0), Blocks.STONE.defaultBlockState());
        FluidState fallingWater = water.setValue(FlowingFluid.FALLING, true);
        requirePackedFlowMatchesVanilla(fallingWater, fluidGetter(fallingStates), center, "falling solid-face flow");
    }

    private static void requirePackedFlowMatchesVanilla(
            FluidState fluid,
            BlockAndTintGetter getter,
            BlockPos position,
            String scenario
    ) {
        Vec3 vanilla = fluid.getFlow(getter, position);
        int packed = ChunkSectionExtractor.packedFluidFlow(
                fluid,
                getter,
                position,
                new BlockPos.MutableBlockPos(),
                new BlockPos.MutableBlockPos()
        );
        require((byte) packed == ChunkSectionExtractor.quantizeFluidFlow(vanilla.x),
                scenario + " X component must match vanilla quantization");
        require((byte) (packed >>> Byte.SIZE) == ChunkSectionExtractor.quantizeFluidFlow(vanilla.z),
                scenario + " Z component must match vanilla quantization");
    }

    private static BlockAndTintGetter fluidGetter(Map<Long, BlockState> states) {
        return new BlockAndTintGetter() {
            @Override
            public CardinalLighting cardinalLighting() {
                return CardinalLighting.DEFAULT;
            }

            @Override
            public LevelLightEngine getLightEngine() {
                return LevelLightEngine.EMPTY;
            }

            @Override
            public int getBlockTint(BlockPos position, ColorResolver resolver) {
                return -1;
            }

            @Override
            public @Nullable BlockEntity getBlockEntity(BlockPos position) {
                return null;
            }

            @Override
            public BlockState getBlockState(BlockPos position) {
                return states.getOrDefault(
                        BlockPos.asLong(position.getX(), position.getY(), position.getZ()),
                        Blocks.AIR.defaultBlockState()
                );
            }

            @Override
            public FluidState getFluidState(BlockPos position) {
                return getBlockState(position).getFluidState();
            }

            @Override
            public int getHeight() {
                return 384;
            }

            @Override
            public int getMinY() {
                return -64;
            }
        };
    }

    private static BlockState[] filled(BlockState state) {
        BlockState[] states = new BlockState[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        Arrays.fill(states, state);
        return states;
    }

    private static int index(int x, int y, int z) {
        return SectionVoxelSnapshot.localBlockIndex(x, y, z);
    }

    private static void expectFailure(Runnable operation) {
        try {
            operation.run();
            throw new AssertionError("expected invalid lighting dependency input to fail");
        } catch (IllegalArgumentException | IllegalStateException expected) {
            // Expected contract rejection.
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
