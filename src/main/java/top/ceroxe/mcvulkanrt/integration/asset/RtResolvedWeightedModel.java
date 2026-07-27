package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.util.RandomSource;

import java.util.Objects;

final class RtResolvedWeightedModel implements RtResolvedModel {
    private final RtResolvedModel[] models;
    private final int[] cumulativeWeights;
    private final int totalWeight;

    RtResolvedWeightedModel(RtResolvedModel[] models, int[] weights) {
        this.models = Objects.requireNonNull(models, "models").clone();
        int[] sourceWeights = Objects.requireNonNull(weights, "weights");
        if (models.length == 0 || models.length != sourceWeights.length) {
            throw new IllegalArgumentException("weighted model arrays must be non-empty and aligned");
        }
        cumulativeWeights = new int[sourceWeights.length];
        int total = 0;
        for (int index = 0; index < sourceWeights.length; index++) {
            Objects.requireNonNull(this.models[index], "model");
            if (sourceWeights[index] <= 0) {
                throw new IllegalArgumentException("model weights must be positive");
            }
            total = Math.addExact(total, sourceWeights[index]);
            cumulativeWeights[index] = total;
        }
        totalWeight = total;
    }

    @Override
    public void collectParts(RandomSource random, RtPartCollector output) {
        int selection = random.nextInt(totalWeight);
        int low = 0;
        int high = cumulativeWeights.length - 1;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (selection < cumulativeWeights[middle]) high = middle;
            else low = middle + 1;
        }
        models[low].collectParts(random, output);
    }

    @Override
    public void collectAllParts(RtPartCollector output) {
        for (RtResolvedModel model : models) model.collectAllParts(output);
    }

    @Override
    public int requiredRequirements(RtAssetResourceGeneration resources) {
        int required = models[0].requiredRequirements(resources);
        for (int index = 1; index < models.length; index++) {
            required &= models[index].requiredRequirements(resources);
        }
        return required;
    }

    @Override
    public int possibleRequirements(RtAssetResourceGeneration resources) {
        int possible = 0;
        for (RtResolvedModel model : models) possible |= model.possibleRequirements(resources);
        return possible;
    }
}
