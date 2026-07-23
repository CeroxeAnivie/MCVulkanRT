package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionBoundarySnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

/** Worker-confined mutable staging. Published snapshots defensively freeze every array. */
final class McSectionSnapshotScratch {
    final int[] blockStateIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final int[] fluidStateIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final int[] fluidFamilyIds = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final byte[] fluidAmounts = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final byte[] fluidFlowX = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final byte[] fluidFlowZ = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final int[] mapColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final int[] tint0 = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final int[] tint1 = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final int[] tint2 = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final int[] tint3 = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final int[] fluidColors = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final byte[] lightEmissions = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final byte[] materialFlags = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final byte[] shadeBrightness = new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
    final SectionBoundarySnapshot.Builder boundary = SectionBoundarySnapshot.builder();
}
