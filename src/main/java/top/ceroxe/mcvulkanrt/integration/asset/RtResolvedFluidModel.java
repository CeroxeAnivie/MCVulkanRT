package top.ceroxe.mcvulkanrt.integration.asset;

/** Detached fluid material selection; per-voxel tint/flow/height remain Section inputs. */
public record RtResolvedFluidModel(
        long stillMaterialId,
        long flowingMaterialId,
        long overlayMaterialId,
        boolean tinted,
        boolean animated
) {
    public RtResolvedFluidModel {
        if (stillMaterialId < 0L || flowingMaterialId < 0L || overlayMaterialId < -1L) {
            throw new IllegalArgumentException("fluid material IDs are invalid");
        }
    }

}
