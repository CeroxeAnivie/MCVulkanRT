package top.ceroxe.mcvulkanrt.integration.snapshot;

/**
 * Synchronous client-thread sink used to copy Minecraft values into a renderer-owned lease.
 * Implementations reject duplicates, missing cells, out-of-range coordinates and late writes.
 */
public interface RtSectionCaptureTarget {
    /** Declares an owner-verified all-air center Section; no halo payload is semantically read. */
    void emptySection();

    void voxel(
            int localX,
            int localY,
            int localZ,
            int blockStateId,
            int fluidStateId,
            int packedLight,
            float shadeBrightness,
            boolean collisionShapeFullBlock
    );

    void aoOcclusion(int localX, int localY, int localZ, boolean translucent);

    void sectionShading(
            boolean ambientOcclusionEnabled,
            float down, float up, float north, float south, float west, float east
    );

    void centerVoxel(
            int localX,
            int localY,
            int localZ,
            long modelSeed
    );

    void modelTints(
            int localX,
            int localY,
            int localZ,
            int count,
            int color0,
            int color1,
            int color2,
            int color3
    );

    void fluidSurface(
            int localX, int localY, int localZ,
            int tintRgb, float flowX, float flowZ
    );

    void blockEntity(long blockPos);
}
