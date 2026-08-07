package top.ceroxe.mcvulkanrt.integration.transientstate;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Single-frame dependency accumulator; all arrays become immutable only at delta publication. */
final class RtTransientSceneAssetAccumulator {
    private final LongOpenHashSet stagedTextureIds = new LongOpenHashSet();
    private final LongOpenHashSet stagedMaterialIds = new LongOpenHashSet();
    private TextureAsset[] textures = new TextureAsset[16];
    private MaterialAsset[] materials = new MaterialAsset[16];
    private MeshAsset[] meshes = new MeshAsset[4];
    private SceneInstance[] instances = new SceneInstance[4];
    private long[] removedMeshes = new long[4];
    private long[] removedInstances = new long[4];
    private int textureCount;
    private int materialCount;
    private int meshCount;
    private int instanceCount;
    private int removedMeshCount;
    private int removedInstanceCount;

    void begin() {
        clearStaging();
    }

    void addTexture(TextureAsset texture, LongOpenHashSet acceptedIds) {
        if (acceptedIds.contains(texture.id()) || !stagedTextureIds.add(texture.id())) return;
        if (textureCount == textures.length) textures = Arrays.copyOf(textures, textures.length << 1);
        textures[textureCount++] = texture;
    }

    void addMaterial(MaterialAsset material, LongOpenHashSet acceptedIds) {
        if (acceptedIds.contains(material.id()) || !stagedMaterialIds.add(material.id())) return;
        if (materialCount == materials.length) {
            materials = Arrays.copyOf(materials, materials.length << 1);
        }
        materials[materialCount++] = material;
    }

    void addMesh(MeshAsset mesh) {
        if (meshCount == meshes.length) meshes = Arrays.copyOf(meshes, meshes.length << 1);
        meshes[meshCount++] = mesh;
    }

    void addInstance(SceneInstance instance) {
        if (instanceCount == instances.length) {
            instances = Arrays.copyOf(instances, instances.length << 1);
        }
        instances[instanceCount++] = instance;
    }

    void removeMesh(long id) {
        if (removedMeshCount == removedMeshes.length) {
            removedMeshes = Arrays.copyOf(removedMeshes, removedMeshes.length << 1);
        }
        removedMeshes[removedMeshCount++] = id;
    }

    void removeInstance(long id) {
        if (removedInstanceCount == removedInstances.length) {
            removedInstances = Arrays.copyOf(removedInstances, removedInstances.length << 1);
        }
        removedInstances[removedInstanceCount++] = id;
    }

    RtTransientSceneDelta build(
            long environmentRevision,
            long environmentLevelEpoch,
            long resourceGeneration,
            long mappedKindMask
    ) {
        return new RtTransientSceneDelta(
                environmentRevision, environmentLevelEpoch, resourceGeneration, mappedKindMask,
                Arrays.copyOf(textures, textureCount),
                Arrays.copyOf(materials, materialCount),
                Arrays.copyOf(meshes, meshCount),
                Arrays.copyOf(instances, instanceCount),
                Arrays.copyOf(removedMeshes, removedMeshCount),
                Arrays.copyOf(removedInstances, removedInstanceCount)
        );
    }

    int meshCount() { return meshCount; }
    int instanceCount() { return instanceCount; }
    int removedMeshCount() { return removedMeshCount; }
    int removedInstanceCount() { return removedInstanceCount; }

    void clearStaging() {
        // The immutable delta owns clones. Clear the reusable staging arrays so a rejected or
        // accepted high-cardinality frame cannot pin its assets until unrelated later traffic.
        Arrays.fill(textures, 0, textureCount, null);
        Arrays.fill(materials, 0, materialCount, null);
        Arrays.fill(meshes, 0, meshCount, null);
        Arrays.fill(instances, 0, instanceCount, null);
        textureCount = 0;
        materialCount = 0;
        meshCount = 0;
        instanceCount = 0;
        removedMeshCount = 0;
        removedInstanceCount = 0;
        stagedTextureIds.clear();
        stagedMaterialIds.clear();
    }
}
