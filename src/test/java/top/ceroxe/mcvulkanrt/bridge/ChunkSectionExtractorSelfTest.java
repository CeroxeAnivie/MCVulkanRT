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
