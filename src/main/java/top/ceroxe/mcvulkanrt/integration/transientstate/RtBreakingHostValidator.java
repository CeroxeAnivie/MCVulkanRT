package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Validates the exact state/progress/resource closure required by a future surface overlay. */
final class RtBreakingHostValidator {
    private RtBreakingHostValidator() {
    }

    static RtTransientHostPreparationResult validate(
            RtBlockBreakingPayloadBuffer source,
            long expectedCount,
            RtAssetResourceGeneration resources,
            RtTransientHostPreparationScratch scratch
    ) {
        int count = source.size();
        if (count <= 0 || expectedCount != count) {
            return RtTransientHostPreparationResult.INVALID_FRAME;
        }
        for (int index = 0; index < count; index++) {
            int stateId = source.blockStateId(index);
            int progress = source.progress(index);
            if (!resources.isModelBlockState(stateId)
                    || progress < 0 || progress > 9) {
                return RtTransientHostPreparationResult.INVALID_FRAME;
            }
            TextureAsset texture = resources.breakingTexture(progress);
            if (texture == null) return RtTransientHostPreparationResult.BLOCKED_TEXTURE;
            scratch.mix(source.blockPosition(index));
            scratch.mix(stateId);
            scratch.mix(progress);
            scratch.mix(texture.id());
        }
        scratch.addPayloads(count);
        scratch.addBytes(source.payloadBytes());
        return RtTransientHostPreparationResult.READY;
    }
}
