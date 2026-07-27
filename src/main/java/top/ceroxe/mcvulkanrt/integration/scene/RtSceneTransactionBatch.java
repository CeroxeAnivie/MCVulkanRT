package top.ceroxe.mcvulkanrt.integration.scene;

import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.rt.renderer.api.SceneTransaction;

/** One immutable transaction plus every G7 result lease retained through its acceptance. */
final class RtSceneTransactionBatch {
    final SceneTransaction transaction;
    final RtAssetBuildResult[] results;
    final long resourceGeneration;
    final boolean reset;
    final long resetSequence;
    final long assemblyNanos;
    RtSceneApplyGateway.ApplyTicket ticket;
    long admittedNanos;

    RtSceneTransactionBatch(
            SceneTransaction transaction,
            RtAssetBuildResult[] results,
            long resourceGeneration,
            boolean reset,
            long resetSequence,
            long assemblyNanos
    ) {
        this.transaction = transaction;
        this.results = results;
        this.resourceGeneration = resourceGeneration;
        this.reset = reset;
        this.resetSequence = resetSequence;
        this.assemblyNanos = assemblyNanos;
    }

    void closeResults() {
        for (RtAssetBuildResult result : results) {
            if (result != null && result.isOpen()) result.close();
        }
    }
}
