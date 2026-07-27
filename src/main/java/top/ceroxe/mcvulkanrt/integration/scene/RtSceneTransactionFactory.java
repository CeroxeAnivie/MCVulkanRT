package top.ceroxe.mcvulkanrt.integration.scene;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetIds;
import top.ceroxe.rt.renderer.api.SceneTransaction;

/** Dependency-ordered transaction construction, isolated from admission and acceptance state. */
final class RtSceneTransactionFactory {
    private final LongOpenHashSet meshUpserts = new LongOpenHashSet();
    private final LongOpenHashSet instanceUpserts = new LongOpenHashSet();
    private final LongOpenHashSet meshRemovals = new LongOpenHashSet();
    private final LongOpenHashSet instanceRemovals = new LongOpenHashSet();

    Built build(
            long revision,
            boolean reset,
            long resetSequence,
            long acceptedResourceGeneration,
            RtAssetBuildResult[] results,
            RtSceneRetirementLedger retirements,
            int maximumChanges
    ) {
        long started = System.nanoTime();
        SceneTransaction.Builder builder = SceneTransaction.builder(revision);
        if (reset) builder.resetScene();
        clearIds();

        RtAssetBuildResult firstNonEmpty = null;
        long resourceGeneration = 0L;
        for (RtAssetBuildResult result : results) {
            if (result.empty()) continue;
            long generation = result.stamp().resources().assetResources().generation();
            if (firstNonEmpty == null) {
                firstNonEmpty = result;
                resourceGeneration = generation;
            } else if (generation != resourceGeneration) {
                throw new IllegalStateException("one transaction crossed resource generations");
            }
        }

        long textures = 0L;
        long materials = 0L;
        long meshes = 0L;
        long instances = 0L;
        long removedMeshCount = 0L;
        long removedInstanceCount = 0L;
        if (firstNonEmpty != null && (reset || resourceGeneration != acceptedResourceGeneration)) {
            for (int index = 0; index < firstNonEmpty.textureCount(); index++) {
                builder.upsert(firstNonEmpty.texture(index));
                textures++;
            }
            for (int index = 0; index < firstNonEmpty.materialCount(); index++) {
                builder.upsert(firstNonEmpty.material(index));
                materials++;
            }
        }

        for (RtAssetBuildResult result : results) {
            if (result.empty()) {
                if (!reset) {
                    appendRemoval(builder, result.ids());
                    removedMeshCount++;
                    removedInstanceCount++;
                }
                continue;
            }
            RtSectionAssetIds ids = result.ids();
            if (!meshUpserts.add(ids.meshId()) || !instanceUpserts.add(ids.instanceId())) {
                throw new IllegalStateException("duplicate Section asset identity in one batch");
            }
            if (result.mesh().id() != ids.meshId()
                    || result.instance().id() != ids.instanceId()
                    || result.instance().meshAssetId() != ids.meshId()) {
                throw new IllegalStateException("G7 result identity diverges from its asset closure");
            }
            builder.upsert(result.mesh());
            builder.upsert(result.instance());
            meshes++;
            instances++;
        }

        int preparedRetirements;
        if (reset) {
            preparedRetirements = retirements.prepareForReset(revision);
        } else {
            preparedRetirements = retirements.prepareRemovals(
                    builder, revision, Math.max(0, maximumChanges - results.length),
                    meshUpserts, instanceUpserts, meshRemovals, instanceRemovals
            );
            removedMeshCount += preparedRetirements;
            removedInstanceCount += preparedRetirements;
        }

        SceneTransaction transaction = builder.build();
        long elapsed = System.nanoTime() - started;
        return new Built(
                new RtSceneTransactionBatch(
                        transaction, results, resourceGeneration, reset,
                        reset ? resetSequence : 0L, elapsed
                ),
                textures, materials, meshes, instances,
                removedMeshCount, removedInstanceCount, preparedRetirements
        );
    }

    private void appendRemoval(SceneTransaction.Builder builder, RtSectionAssetIds ids) {
        if (!instanceRemovals.add(ids.instanceId()) || !meshRemovals.add(ids.meshId())) {
            throw new IllegalStateException("duplicate Section removal identity in one batch");
        }
        builder.removeInstance(ids.instanceId());
        builder.removeMesh(ids.meshId());
    }

    private void clearIds() {
        meshUpserts.clear();
        instanceUpserts.clear();
        meshRemovals.clear();
        instanceRemovals.clear();
    }

    record Built(
            RtSceneTransactionBatch batch,
            long textures,
            long materials,
            long meshes,
            long instances,
            long removedMeshes,
            long removedInstances,
            int preparedRetirements
    ) {
    }
}
