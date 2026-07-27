package top.ceroxe.mcvulkanrt.integration.asset;

/** Stable API IDs and monotonic asset generation for one exact Section owner generation. */
public record RtSectionAssetIds(long meshId, long instanceId, long assetGeneration) {
    public RtSectionAssetIds {
        if (meshId < 0L || instanceId < 0L || assetGeneration <= 0L) {
            throw new IllegalArgumentException("asset IDs must be non-negative and generation positive");
        }
    }
}
