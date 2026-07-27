package top.ceroxe.mcvulkanrt.integration.snapshot;

/**
 * Synchronous client-thread sink used to copy Minecraft values into a renderer-owned lease.
 * Implementations reject duplicates, missing cells, out-of-range coordinates and late writes.
 */
public interface RtSectionCaptureTarget {
    void voxel(
            int localX,
            int localY,
            int localZ,
            int blockStateId,
            int fluidStateId,
            int packedLight
    );

    void centerVoxel(
            int localX,
            int localY,
            int localZ,
            long modelSeed,
            int grassTintRgb,
            int foliageTintRgb,
            int dryFoliageTintRgb,
            int waterTintRgb
    );

    void blockEntity(long blockPos);
}
