package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.util.RandomSource;

/** Renderer-owned immutable equivalent of vanilla's baked model selection graph. */
public sealed interface RtResolvedModel permits RtResolvedSingleModel,
        RtResolvedWeightedModel, RtResolvedMultipartModel {
    void collectParts(RandomSource random, RtPartCollector output);

    void collectAllParts(RtPartCollector output);

    int requiredRequirements(RtAssetResourceGeneration resources);

    int possibleRequirements(RtAssetResourceGeneration resources);
}
