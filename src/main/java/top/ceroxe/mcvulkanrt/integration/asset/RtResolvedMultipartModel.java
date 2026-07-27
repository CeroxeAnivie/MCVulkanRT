package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.util.RandomSource;

import java.util.Objects;

final class RtResolvedMultipartModel implements RtResolvedModel {
    private final RtResolvedModel[] models;

    RtResolvedMultipartModel(RtResolvedModel[] models) {
        this.models = Objects.requireNonNull(models, "models").clone();
        for (RtResolvedModel model : this.models) Objects.requireNonNull(model, "model");
    }

    @Override
    public void collectParts(RandomSource random, RtPartCollector output) {
        // Vanilla draws one seed then replays it for every selected multipart child.
        long sharedSeed = random.nextLong();
        for (RtResolvedModel model : models) {
            random.setSeed(sharedSeed);
            model.collectParts(random, output);
        }
    }

    @Override
    public void collectAllParts(RtPartCollector output) {
        for (RtResolvedModel model : models) model.collectAllParts(output);
    }

    @Override
    public int requiredRequirements(RtAssetResourceGeneration resources) {
        int required = 0;
        for (RtResolvedModel model : models) required |= model.requiredRequirements(resources);
        return required;
    }

    @Override
    public int possibleRequirements(RtAssetResourceGeneration resources) {
        int possible = 0;
        for (RtResolvedModel model : models) possible |= model.possibleRequirements(resources);
        return possible;
    }
}
