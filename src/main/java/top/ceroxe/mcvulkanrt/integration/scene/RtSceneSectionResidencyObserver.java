package top.ceroxe.mcvulkanrt.integration.scene;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetIds;

/**
 * Exact post-acceptance observations used by the host Section residency policy.
 *
 * <p>Callbacks run on the scene single-writer after Provider acceptance, or after exact local
 * acceptance when an identity-less EMPTY result has no Provider-visible change. Implementations
 * must be allocation-bounded and must never call the Provider or mutate Minecraft authority.</p>
 */
public interface RtSceneSectionResidencyObserver {
    RtSceneSectionResidencyObserver NOOP = new RtSceneSectionResidencyObserver() {
        @Override
        public void acceptedResult(RtAssetBuildResult result) {
        }

        @Override
        public void acceptedRetirement(
                long sectionKey,
                long levelEpoch,
                long recordGeneration,
                RtSectionAssetIds ids
        ) {
        }

        @Override
        public void acceptedReset() {
        }
    };

    void acceptedResult(RtAssetBuildResult result);

    void acceptedRetirement(
            long sectionKey,
            long levelEpoch,
            long recordGeneration,
            RtSectionAssetIds ids
    );

    void acceptedReset();
}
