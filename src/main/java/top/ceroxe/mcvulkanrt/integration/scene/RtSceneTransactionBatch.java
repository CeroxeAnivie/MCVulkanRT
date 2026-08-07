package top.ceroxe.mcvulkanrt.integration.scene;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.TextureAsset;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneDelta;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneDelta;

/** One immutable transaction plus every G7 result lease retained through its acceptance. */
final class RtSceneTransactionBatch {
    final SceneTransaction transaction;
    final RtAssetBuildResult[] results;
    final TextureAsset[] textureUpdates;
    final long textureUpdateGeneration;
    final long resourceGeneration;
    /** True only when this batch carries the complete Section texture/material closure. */
    final boolean publishesSectionResourceClosure;
    final RtActorSceneDelta actorDelta;
    final RtTransientSceneDelta transientDelta;
    final boolean reset;
    final long resetSequence;
    final long assemblyNanos;
    RtSceneApplyGateway.ApplyTicket ticket;
    long admittedNanos;

    RtSceneTransactionBatch(
            SceneTransaction transaction,
            RtAssetBuildResult[] results,
            TextureAsset[] textureUpdates,
            long textureUpdateGeneration,
            long resourceGeneration,
            boolean publishesSectionResourceClosure,
            RtActorSceneDelta actorDelta,
            RtTransientSceneDelta transientDelta,
            boolean reset,
            long resetSequence,
            long assemblyNanos
    ) {
        this.transaction = transaction;
        this.results = results;
        this.textureUpdates = textureUpdates;
        this.textureUpdateGeneration = textureUpdateGeneration;
        this.resourceGeneration = resourceGeneration;
        this.publishesSectionResourceClosure = publishesSectionResourceClosure;
        this.actorDelta = actorDelta;
        this.transientDelta = transientDelta;
        this.reset = reset;
        this.resetSequence = resetSequence;
        this.assemblyNanos = assemblyNanos;
    }

    void closeResults() {
        for (RtAssetBuildResult result : results) {
            // Ownership is exact: every batch element must still be open here. Let close()'s
            // atomic token detect a duplicate instead of adding a redundant volatile pre-read
            // that could also turn an ownership bug into a silent skip.
            if (result != null) result.close();
        }
    }
}
