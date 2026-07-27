package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;

/** Supplies the atomically published renderer-owned model/texture generation. */
@FunctionalInterface
public interface RtAssetResourceSource {
    RtAssetResourceGeneration current();

    static RtAssetResourceSource unavailable() {
        return RtAssetResourceGeneration::unavailable;
    }
}
