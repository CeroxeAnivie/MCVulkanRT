package top.ceroxe.mcvulkanrt.integration.scene;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetIds;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.TextureAsset;
import top.ceroxe.mcvulkanrt.integration.actor.RtActorSceneDelta;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtTransientSceneDelta;

/** Dependency-ordered transaction construction, isolated from admission and acceptance state. */
final class RtSceneTransactionFactory {
    private final LongOpenHashSet meshUpserts = new LongOpenHashSet();
    private final LongOpenHashSet instanceUpserts = new LongOpenHashSet();
    private final LongOpenHashSet meshRemovals = new LongOpenHashSet();
    private final LongOpenHashSet instanceRemovals = new LongOpenHashSet();
    private final Long2ObjectOpenHashMap<TextureAsset> resourceTextureReplacements =
            new Long2ObjectOpenHashMap<>();

    Built build(
            long revision,
            boolean reset,
            long resetSequence,
            long acceptedResourceGeneration,
            long acceptedSectionResourceClosureGeneration,
            long resetTargetResourceGeneration,
            RtAssetBuildResult[] results,
            TextureAsset[] textureUpdates,
            long textureUpdateGeneration,
            RtActorSceneDelta actorDelta,
            RtTransientSceneDelta transientDelta,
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
        if (reset && resourceGeneration == 0L) resourceGeneration = resetTargetResourceGeneration;

        long textures = 0L;
        long materials = 0L;
        long meshes = 0L;
        long instances = 0L;
        long removedMeshCount = 0L;
        long removedInstanceCount = 0L;
        boolean joinsResourceClosure = textureUpdates.length != 0 && resourceGeneration != 0L
                && resourceGeneration == textureUpdateGeneration;
        boolean updatesAcceptedClosure = textureUpdates.length != 0 && !reset
                && resourceGeneration == 0L
                && textureUpdateGeneration == acceptedResourceGeneration;
        if (textureUpdates.length != 0 && !joinsResourceClosure && !updatesAcceptedClosure) {
            throw new IllegalStateException("animation texture update crossed its accepted resource generation");
        }
        resourceTextureReplacements.clear();
        if (joinsResourceClosure) {
            for (TextureAsset texture : textureUpdates) {
                if (resourceTextureReplacements.put(texture.id(), texture) != null) {
                    throw new IllegalStateException("duplicate animation texture update");
                }
            }
        }
        // A reset establishes an epoch boundary, not an asset closure. In particular, sprite
        // animation may already have a newest texture phase queued while no Section asset has
        // ever supplied the materials those textures belong to. Only this complete closure makes
        // subsequent texture-only transactions safe.
        boolean publishesSectionResourceClosure = firstNonEmpty != null
                && (reset || resourceGeneration != acceptedSectionResourceClosureGeneration);
        if (publishesSectionResourceClosure) {
            for (int index = 0; index < firstNonEmpty.textureCount(); index++) {
                TextureAsset base = firstNonEmpty.texture(index);
                TextureAsset replacement = resourceTextureReplacements.remove(base.id());
                builder.upsert(replacement == null ? base : replacement);
                textures++;
            }
            if (!resourceTextureReplacements.isEmpty()) {
                throw new IllegalStateException("animation update is absent from its resource closure");
            }
            for (int index = 0; index < firstNonEmpty.materialCount(); index++) {
                builder.upsert(firstNonEmpty.material(index));
                materials++;
            }
        }
        if (updatesAcceptedClosure) {
            for (TextureAsset texture : textureUpdates) {
                builder.upsert(texture);
                textures++;
            }
        }

        if (actorDelta != null) {
            if (actorDelta.resourceGeneration() != resourceGeneration
                    && resourceGeneration != 0L) {
                throw new IllegalStateException("actor and Section assets crossed resource generations");
            }
            if (resourceGeneration == 0L) resourceGeneration = actorDelta.resourceGeneration();
            for (int index = 0; index < actorDelta.textureCount(); index++) {
                builder.upsert(actorDelta.texture(index));
                textures++;
            }
            for (int index = 0; index < actorDelta.materialCount(); index++) {
                builder.upsert(actorDelta.material(index));
                materials++;
            }
        }
        if (transientDelta != null) {
            if (transientDelta.resourceGeneration() != resourceGeneration
                    && resourceGeneration != 0L) {
                throw new IllegalStateException(
                        "transient and persistent assets crossed resource generations"
                );
            }
            if (actorDelta != null
                    && (actorDelta.environmentRevision()
                    != transientDelta.environmentRevision()
                    || actorDelta.environmentLevelEpoch()
                    != transientDelta.environmentLevelEpoch())) {
                throw new IllegalStateException(
                        "actor and transient assets crossed environment revisions"
                );
            }
            if (resourceGeneration == 0L) {
                resourceGeneration = transientDelta.resourceGeneration();
            }
            for (int index = 0; index < transientDelta.textureCount(); index++) {
                builder.upsert(transientDelta.texture(index));
                textures++;
            }
            for (int index = 0; index < transientDelta.materialCount(); index++) {
                builder.upsert(transientDelta.material(index));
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
        if (actorDelta != null) {
            for (int index = 0; index < actorDelta.meshCount(); index++) {
                if (!meshUpserts.add(actorDelta.mesh(index).id())) {
                    throw new IllegalStateException("duplicate actor mesh identity in one batch");
                }
                builder.upsert(actorDelta.mesh(index));
                meshes++;
            }
            for (int index = 0; index < actorDelta.instanceCount(); index++) {
                if (!instanceUpserts.add(actorDelta.instance(index).id())) {
                    throw new IllegalStateException("duplicate actor instance identity in one batch");
                }
                builder.upsert(actorDelta.instance(index));
                instances++;
            }
            if (!reset) {
                for (int index = 0; index < actorDelta.removedInstanceCount(); index++) {
                    long id = actorDelta.removedInstanceId(index);
                    if (!instanceRemovals.add(id)) {
                        throw new IllegalStateException("duplicate actor instance removal");
                    }
                    builder.removeInstance(id);
                    removedInstanceCount++;
                }
                for (int index = 0; index < actorDelta.removedMeshCount(); index++) {
                    long id = actorDelta.removedMeshId(index);
                    if (!meshRemovals.add(id)) {
                        throw new IllegalStateException("duplicate actor mesh removal");
                    }
                    builder.removeMesh(id);
                    removedMeshCount++;
                }
            }
        }
        if (transientDelta != null) {
            for (int index = 0; index < transientDelta.meshCount(); index++) {
                long id = transientDelta.mesh(index).id();
                if (!meshUpserts.add(id) || meshRemovals.contains(id)) {
                    throw new IllegalStateException("duplicate transient mesh identity in one batch");
                }
                builder.upsert(transientDelta.mesh(index));
                meshes++;
            }
            for (int index = 0; index < transientDelta.instanceCount(); index++) {
                long id = transientDelta.instance(index).id();
                if (!instanceUpserts.add(id) || instanceRemovals.contains(id)) {
                    throw new IllegalStateException(
                            "duplicate transient instance identity in one batch"
                    );
                }
                builder.upsert(transientDelta.instance(index));
                instances++;
            }
            if (!reset) {
                for (int index = 0; index < transientDelta.removedInstanceCount(); index++) {
                    long id = transientDelta.removedInstanceId(index);
                    if (!instanceRemovals.add(id) || instanceUpserts.contains(id)) {
                        throw new IllegalStateException("conflicting transient instance removal");
                    }
                    builder.removeInstance(id);
                    removedInstanceCount++;
                }
                for (int index = 0; index < transientDelta.removedMeshCount(); index++) {
                    long id = transientDelta.removedMeshId(index);
                    if (!meshRemovals.add(id) || meshUpserts.contains(id)) {
                        throw new IllegalStateException("conflicting transient mesh removal");
                    }
                    builder.removeMesh(id);
                    removedMeshCount++;
                }
            }
        }

        int preparedRetirements;
        if (reset) {
            preparedRetirements = retirements.prepareForReset(revision);
        } else {
            RtSceneRetirementLedger.PreparedRemovals prepared = retirements.prepareRemovals(
                    builder, revision, Math.max(0, maximumChanges - results.length),
                    meshUpserts, instanceUpserts, meshRemovals, instanceRemovals
            );
            preparedRetirements = prepared.owners();
            removedMeshCount += prepared.meshes();
            removedInstanceCount += prepared.instances();
        }

        SceneTransaction transaction = builder.build();
        long elapsed = System.nanoTime() - started;
        return new Built(
                new RtSceneTransactionBatch(
                        transaction, results, textureUpdates, textureUpdateGeneration,
                        resourceGeneration, publishesSectionResourceClosure, actorDelta,
                        transientDelta, reset,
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
