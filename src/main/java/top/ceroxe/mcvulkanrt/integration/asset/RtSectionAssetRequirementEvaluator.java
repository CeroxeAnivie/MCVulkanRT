package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.util.RandomSource;

/**
 * Reusable exact model-variant evaluator for the client-thread admission path. The resource
 * generation first supplies a cheap all-variant mask; only states with a possible blocker replay
 * the deterministic model seed here.
 */
public final class RtSectionAssetRequirementEvaluator implements RtPartCollector {
    private final RandomSource random = RandomSource.create(0L);
    private RtAssetResourceGeneration resources;
    private int requirementMask;

    public int selectedRequirements(
            RtAssetResourceGeneration resources,
            int blockStateId,
            long modelSeed
    ) {
        if (resources == null) throw new NullPointerException("resources");
        RtResolvedModel model = resources.model(blockStateId);
        if (model == null) throw new IllegalArgumentException("unknown block state ID");
        this.resources = resources;
        requirementMask = 0;
        try {
            random.setSeed(modelSeed);
            model.collectParts(random, this);
            return requirementMask;
        } finally {
            this.resources = null;
            requirementMask = 0;
        }
    }

    @Override
    public void accept(int partId) {
        requirementMask |= resources.part(partId).requirementMask();
    }
}
