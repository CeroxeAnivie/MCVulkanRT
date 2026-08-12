package top.ceroxe.mcvulkanrt.integration.api;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.function.ToLongFunction;
import top.ceroxe.mcvulkanrt.integration.capture.RtPreparedSceneSnapshot;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.PrimitiveInstance;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.TextureAsset;

/**
 * Transactional accepted-state owner for self-contained prepared-scene snapshots.
 *
 * <p>{@link #plan} is side-effect free. The caller may append the returned mutations to a larger
 * terrain transaction and commits this owner only after that complete transaction builds. This
 * keeps failure isolation explicit without coupling the final-geometry compiler to Provider
 * backpressure or to terrain identity allocation.</p>
 */
final class RtPreparedSceneTransactionState {
    private static final int MAX_ASSETS_PER_KIND = 4_096;

    private Map<Long, TextureAsset> textures = Map.of();
    private Map<Long, MaterialAsset> materials = Map.of();
    private Map<Long, MeshAsset> meshes = Map.of();
    private Map<Long, SceneInstance> instances = Map.of();
    private long resourceGeneration;

    Plan plan(RtPreparedSceneSnapshot snapshot, long terrainTextureId) {
        RtPreparedAssetIds.collect(snapshot, terrainTextureId);
        long candidateGeneration = snapshot == null ? 0L : snapshot.resourceGeneration();
        // TextureAsset deliberately has no value equality in the public API. Within one detached
        // Minecraft resource generation, a stable texture id is the content identity; comparing
        // object identity here would turn every wrapper publication into a persistent Provider
        // upload and starve frame submission. A generation change still starts from an empty
        // baseline so changed bytes can never be silently retained.
        Map<Long, TextureAsset> acceptedTextures = candidateGeneration == resourceGeneration
                ? textures : Map.of();
        AssetPlan<TextureAsset> texturePlan = assetPlan(
                acceptedTextures, snapshot == null ? 0 : snapshot.textureCount(),
                snapshot == null ? ignored -> null : snapshot::texture, TextureAsset::id);
        AssetPlan<MaterialAsset> materialPlan = assetPlan(
                materials, snapshot == null ? 0 : snapshot.materialCount(),
                snapshot == null ? ignored -> null : snapshot::material, MaterialAsset::id);
        AssetPlan<MeshAsset> meshPlan = assetPlan(
                meshes, snapshot == null ? 0 : snapshot.meshCount(),
                snapshot == null ? ignored -> null : snapshot::mesh, MeshAsset::id);
        AssetPlan<SceneInstance> instancePlan = assetPlan(
                instances, snapshot == null ? 0 : snapshot.instanceCount(),
                snapshot == null ? ignored -> null : snapshot::instance, SceneInstance::id);
        if (materialPlan.active().size() > MAX_ASSETS_PER_KIND
                || texturePlan.active().size() > MAX_ASSETS_PER_KIND
                || meshPlan.active().size() > MAX_ASSETS_PER_KIND
                || instancePlan.active().size() > MAX_ASSETS_PER_KIND) {
            throw new IllegalArgumentException("prepared scene exceeds bounded cache limits");
        }
        return new Plan(candidateGeneration, texturePlan, materialPlan, meshPlan, instancePlan);
    }

    void commit(Plan plan) {
        resourceGeneration = plan.resourceGeneration();
        textures = plan.textures().active();
        materials = plan.materials().active();
        meshes = plan.meshes().active();
        instances = plan.instances().active();
    }

    void reset() {
        resourceGeneration = 0L;
        textures = Map.of();
        materials = Map.of();
        meshes = Map.of();
        instances = Map.of();
    }

    private static <T> AssetPlan<T> assetPlan(
            Map<Long, T> accepted,
            int candidateCount,
            IntFunction<T> candidateAt,
            ToLongFunction<T> idOf
    ) {
        Map<Long, T> active = new LinkedHashMap<>(Math.max(2, candidateCount));
        ArrayList<T> upserts = new ArrayList<>();
        for (int index = 0; index < candidateCount; index++) {
            T candidate = candidateAt.apply(index);
            long id = idOf.applyAsLong(candidate);
            active.put(id, candidate);
            // Texture identity is handled by the generation-scoped baseline above. For all other
            // assets retain the API value-equality contract so actual mesh/material mutations
            // remain visible to the Provider.
            if (!accepted.containsKey(id) || !Objects.equals(accepted.get(id), candidate)) {
                upserts.add(candidate);
            }
        }
        long[] removals = new long[accepted.size()];
        int removalCount = 0;
        for (long id : accepted.keySet()) {
            if (!active.containsKey(id)) removals[removalCount++] = id;
        }
        return new AssetPlan<>(
                Map.copyOf(active), List.copyOf(upserts), Arrays.copyOf(removals, removalCount));
    }

    record Plan(
            long resourceGeneration,
            AssetPlan<TextureAsset> textures,
            AssetPlan<MaterialAsset> materials,
            AssetPlan<MeshAsset> meshes,
            AssetPlan<SceneInstance> instances
    ) {
        void requireDisjointFrom(
                LongSet terrainMeshIds,
                LongSet terrainInstanceIds,
                LongSet terrainMaterialIds
        ) {
            requireDisjoint(meshes, MeshAsset::id, terrainMeshIds, "mesh");
            requireDisjoint(instances, SceneInstance::id, terrainInstanceIds, "instance");
            requireDisjoint(materials, MaterialAsset::id, terrainMaterialIds, "material");
        }

        void reserveMeshIds(LongOpenHashSet destination) {
            destination.addAll(meshes.active().keySet());
            for (long id : meshes.removals()) destination.add(id);
        }

        void reserveInstanceIds(LongOpenHashSet destination) {
            destination.addAll(instances.active().keySet());
            for (long id : instances.removals()) destination.add(id);
        }

        void reserveMaterialIds(LongOpenHashSet destination) {
            destination.addAll(materials.active().keySet());
            for (long id : materials.removals()) destination.add(id);
        }

        int textureCount() { return textures.active().size(); }
        int materialCount() { return materials.active().size(); }
        int meshCount() { return meshes.active().size(); }
        int instanceCount() { return instances.active().size(); }
        int textureUpserts() { return textures.upserts().size(); }
        int materialUpserts() { return materials.upserts().size(); }
        int meshUpserts() { return meshes.upserts().size(); }
        int instanceUpserts() { return 0; }

        boolean hasPersistentChanges() {
            return !textures.upserts().isEmpty() || textures.removals().length != 0
                    || !materials.upserts().isEmpty() || materials.removals().length != 0
                    || !meshes.upserts().isEmpty() || meshes.removals().length != 0;
        }

        boolean hasPersistentRemovals() {
            return textures.removals().length != 0 || materials.removals().length != 0
                    || meshes.removals().length != 0;
        }

        FramePrimitiveBatch primitiveBatch() {
            FramePrimitiveBatch.Builder batch = FramePrimitiveBatch.builder();
            for (SceneInstance instance : instances.active().values()) {
                batch.add(PrimitiveInstance.from(instance));
            }
            return batch.build();
        }

        void appendTo(SceneTransaction.Builder transaction) {
            for (TextureAsset asset : textures.upserts()) transaction.upsert(asset);
            for (MaterialAsset asset : materials.upserts()) transaction.upsert(asset);
            for (MeshAsset asset : meshes.upserts()) transaction.upsert(asset);
            for (long id : meshes.removals()) transaction.removeMesh(id);
            for (long id : materials.removals()) transaction.removeMaterial(id);
            for (long id : textures.removals()) transaction.removeTexture(id);
        }

        private static <T> void requireDisjoint(
                AssetPlan<T> plan,
                ToLongFunction<T> idOf,
                LongSet terrainIds,
                String kind
        ) {
            for (T asset : plan.active().values()) {
                if (terrainIds.contains(idOf.applyAsLong(asset))) {
                    throw new IllegalArgumentException(
                            "prepared " + kind + " id collides with an accepted terrain asset");
                }
            }
            for (long removedId : plan.removals()) {
                if (terrainIds.contains(removedId)) {
                    throw new IllegalArgumentException(
                            "prepared " + kind + " retirement collides with an accepted terrain asset");
                }
            }
        }
    }

    private record AssetPlan<T>(Map<Long, T> active, List<T> upserts, long[] removals) { }
}
