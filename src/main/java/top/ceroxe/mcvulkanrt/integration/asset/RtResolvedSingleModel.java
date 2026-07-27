package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.util.RandomSource;

record RtResolvedSingleModel(int partId) implements RtResolvedModel {
    RtResolvedSingleModel {
        if (partId < 0) throw new IllegalArgumentException("partId must be non-negative");
    }

    @Override
    public void collectParts(RandomSource random, RtPartCollector output) {
        output.accept(partId);
    }

    @Override
    public void collectAllParts(RtPartCollector output) {
        output.accept(partId);
    }

    @Override
    public int requiredRequirements(RtAssetResourceGeneration resources) {
        return resources.part(partId).requirementMask();
    }

    @Override
    public int possibleRequirements(RtAssetResourceGeneration resources) {
        return requiredRequirements(resources);
    }
}
