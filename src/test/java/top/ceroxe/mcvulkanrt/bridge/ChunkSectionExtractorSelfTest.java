package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Arrays;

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
