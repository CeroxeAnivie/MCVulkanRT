package top.ceroxe.mcvulkanrt.renderer.host;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import top.ceroxe.mcvulkanrt.renderer.api.MaterialAsset;
import top.ceroxe.mcvulkanrt.renderer.api.MeshAsset;
import top.ceroxe.mcvulkanrt.renderer.api.SceneInstance;
import top.ceroxe.mcvulkanrt.renderer.api.SceneLight;
import top.ceroxe.mcvulkanrt.renderer.api.SceneTransaction;
import top.ceroxe.mcvulkanrt.renderer.api.TextureAsset;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.ToLongFunction;

/**
 * Renderer-owned persistent scene authority for the public host API.
 *
 * <p>Validation is completed against the prospective generation before any map
 * is mutated. Consequently an invalid cross-reference cannot publish a partial
 * texture/material/mesh/instance generation. This is the CPU equivalent of an
 * RDG transaction: only a fully valid graph becomes externally observable.</p>
 */
final class PersistentSceneRegistry {
    private final Long2ObjectOpenHashMap<TextureAsset> textures = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<MaterialAsset> materials = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<MeshAsset> meshes = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<SceneInstance> instances = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<SceneLight> lights = new Long2ObjectOpenHashMap<>();

    private long revision = -1L;

    synchronized ApplyResult apply(SceneTransaction transaction) {
        SceneTransaction checked = Objects.requireNonNull(transaction, "transaction");
        if (checked.revision() <= revision) {
            throw new IllegalArgumentException(
                    "scene transaction revision must advance: current=" + revision
                            + ", submitted=" + checked.revision()
            );
        }

        PendingIds pending = PendingIds.from(checked);
        validateProspectiveGeneration(checked, pending);

        int previousTextures = textures.size();
        int previousMaterials = materials.size();
        int previousMeshes = meshes.size();
        int previousInstances = instances.size();
        int previousLights = lights.size();
        if (checked.reset()) {
            clearMaps();
        }

        removeAll(instances, checked.removals().instanceIds());
        removeAll(lights, checked.removals().lightIds());
        removeAll(meshes, checked.removals().meshIds());
        removeAll(materials, checked.removals().materialIds());
        removeAll(textures, checked.removals().textureIds());

        putAll(textures, checked.upserts().textures(), TextureAsset::id);
        putAll(materials, checked.upserts().materials(), MaterialAsset::id);
        putAll(meshes, checked.upserts().meshes(), MeshAsset::id);
        putAll(instances, checked.upserts().instances(), SceneInstance::id);
        putAll(lights, checked.upserts().lights(), SceneLight::id);
        revision = checked.revision();

        return new ApplyResult(
                revision,
                checked.reset(),
                previousTextures,
                textures.size(),
                previousMaterials,
                materials.size(),
                previousMeshes,
                meshes.size(),
                previousInstances,
                instances.size(),
                previousLights,
                lights.size()
        );
    }

    synchronized long revision() {
        return Math.max(0L, revision);
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(
                revision(),
                sortedValues(textures.values(), TextureAsset::id),
                sortedValues(materials.values(), MaterialAsset::id),
                sortedValues(meshes.values(), MeshAsset::id),
                sortedValues(instances.values(), SceneInstance::id),
                sortedValues(lights.values(), SceneLight::id)
        );
    }

    private void validateProspectiveGeneration(SceneTransaction transaction, PendingIds pending) {
        if (!transaction.reset()) {
            for (MaterialAsset material : materials.values()) {
                if (!pending.materialUpserts.contains(material.id()) && !pending.materialRemovals.contains(material.id())) {
                    validateMaterial(material, transaction, pending);
                }
            }
            for (MeshAsset mesh : meshes.values()) {
                if (!pending.meshUpserts.contains(mesh.id()) && !pending.meshRemovals.contains(mesh.id())) {
                    validateMesh(mesh, transaction, pending);
                }
            }
            for (SceneInstance instance : instances.values()) {
                if (!pending.instanceUpserts.contains(instance.id())
                        && !pending.instanceRemovals.contains(instance.id())) {
                    validateInstance(instance, transaction, pending);
                }
            }
        }
        transaction.upserts().materials().forEach(material -> validateMaterial(material, transaction, pending));
        transaction.upserts().meshes().forEach(mesh -> validateMesh(mesh, transaction, pending));
        transaction.upserts().instances().forEach(instance -> validateInstance(instance, transaction, pending));
    }

    private void validateMaterial(
            MaterialAsset material,
            SceneTransaction transaction,
            PendingIds pending
    ) {
        requireOptionalReference(
                material.baseColorTextureId(), textures, pending.textureUpserts, pending.textureRemovals,
                transaction.reset(), "material " + material.id() + " baseColorTexture"
        );
        requireOptionalReference(
                material.normalTextureId(), textures, pending.textureUpserts, pending.textureRemovals,
                transaction.reset(), "material " + material.id() + " normalTexture"
        );
        requireOptionalReference(
                material.metallicRoughnessTextureId(), textures,
                pending.textureUpserts, pending.textureRemovals,
                transaction.reset(), "material " + material.id() + " metallicRoughnessTexture"
        );
        requireOptionalReference(
                material.emissiveTextureId(), textures, pending.textureUpserts, pending.textureRemovals,
                transaction.reset(), "material " + material.id() + " emissiveTexture"
        );
    }

    private void validateMesh(MeshAsset mesh, SceneTransaction transaction, PendingIds pending) {
        LongBuffer materialIds = mesh.triangleMaterialIds();
        while (materialIds.hasRemaining()) {
            long materialId = materialIds.get();
            requireReference(
                    materialId, materials, pending.materialUpserts, pending.materialRemovals,
                    transaction.reset(), "mesh " + mesh.id() + " material"
            );
        }
    }

    private void validateInstance(
            SceneInstance instance,
            SceneTransaction transaction,
            PendingIds pending
    ) {
        requireReference(
                instance.meshAssetId(), meshes, pending.meshUpserts, pending.meshRemovals,
                transaction.reset(), "instance " + instance.id() + " mesh"
        );
    }

    private static <T> void requireOptionalReference(
            long id,
            Long2ObjectOpenHashMap<T> current,
            LongOpenHashSet upserts,
            LongOpenHashSet removals,
            boolean reset,
            String label
    ) {
        if (id >= 0L) {
            requireReference(id, current, upserts, removals, reset, label);
        }
    }

    private static <T> void requireReference(
            long id,
            Long2ObjectOpenHashMap<T> current,
            LongOpenHashSet upserts,
            LongOpenHashSet removals,
            boolean reset,
            String label
    ) {
        boolean exists = upserts.contains(id) || (!reset && !removals.contains(id) && current.containsKey(id));
        if (!exists) {
            throw new IllegalArgumentException(label + " references missing id " + id);
        }
    }

    private void clearMaps() {
        instances.clear();
        lights.clear();
        meshes.clear();
        materials.clear();
        textures.clear();
    }

    private static <T> void removeAll(Long2ObjectOpenHashMap<T> target, LongBuffer ids) {
        while (ids.hasRemaining()) {
            target.remove(ids.get());
        }
    }

    private static <T> void putAll(
            Long2ObjectOpenHashMap<T> target,
            Collection<T> values,
            ToLongFunction<T> idFunction
    ) {
        for (T value : values) {
            target.put(idFunction.applyAsLong(value), value);
        }
    }

    /** Diagnostics and convergence boundaries require deterministic identity order. */
    private static <T> List<T> sortedValues(Collection<T> values, ToLongFunction<T> idFunction) {
        ArrayList<T> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.comparingLong(idFunction));
        return List.copyOf(sorted);
    }

    record ApplyResult(
            long revision,
            boolean reset,
            int previousTextures,
            int textures,
            int previousMaterials,
            int materials,
            int previousMeshes,
            int meshes,
            int previousInstances,
            int instances,
            int previousLights,
            int lights
    ) {
    }

    record Snapshot(
            long revision,
            List<TextureAsset> textures,
            List<MaterialAsset> materials,
            List<MeshAsset> meshes,
            List<SceneInstance> instances,
            List<SceneLight> lights
    ) {
    }

    private record PendingIds(
            LongOpenHashSet textureUpserts,
            LongOpenHashSet materialUpserts,
            LongOpenHashSet meshUpserts,
            LongOpenHashSet instanceUpserts,
            LongOpenHashSet textureRemovals,
            LongOpenHashSet materialRemovals,
            LongOpenHashSet meshRemovals,
            LongOpenHashSet instanceRemovals
    ) {
        static PendingIds from(SceneTransaction transaction) {
            return new PendingIds(
                    ids(transaction.upserts().textures(), TextureAsset::id),
                    ids(transaction.upserts().materials(), MaterialAsset::id),
                    ids(transaction.upserts().meshes(), MeshAsset::id),
                    ids(transaction.upserts().instances(), SceneInstance::id),
                    ids(transaction.removals().textureIds()),
                    ids(transaction.removals().materialIds()),
                    ids(transaction.removals().meshIds()),
                    ids(transaction.removals().instanceIds())
            );
        }

        private static <T> LongOpenHashSet ids(Collection<T> values, ToLongFunction<T> idFunction) {
            LongOpenHashSet ids = new LongOpenHashSet(values.size());
            for (T value : values) {
                ids.add(idFunction.applyAsLong(value));
            }
            return ids;
        }

        private static LongOpenHashSet ids(LongBuffer values) {
            LongOpenHashSet ids = new LongOpenHashSet(values.remaining());
            while (values.hasRemaining()) {
                ids.add(values.get());
            }
            return ids;
        }
    }
}
