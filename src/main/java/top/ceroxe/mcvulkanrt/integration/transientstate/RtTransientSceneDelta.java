package top.ceroxe.mcvulkanrt.integration.transientstate;

import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.TextureAsset;

/** Immutable all-or-nothing mapping of one exact transient/environment frame. */
public record RtTransientSceneDelta(
        long environmentRevision,
        long environmentLevelEpoch,
        long resourceGeneration,
        long mappedKindMask,
        TextureAsset[] textures,
        MaterialAsset[] materials,
        MeshAsset[] meshes,
        SceneInstance[] instances,
        long[] removedMeshIds,
        long[] removedInstanceIds
) {
    public RtTransientSceneDelta {
        if (environmentRevision <= 0L || environmentLevelEpoch <= 0L
                || resourceGeneration <= 0L || mappedKindMask < 0L) {
            throw new IllegalArgumentException("transient scene delta identity is invalid");
        }
        textures = textures.clone();
        materials = materials.clone();
        meshes = meshes.clone();
        instances = instances.clone();
        removedMeshIds = removedMeshIds.clone();
        removedInstanceIds = removedInstanceIds.clone();
    }

    public boolean hasChanges() {
        return textures.length != 0 || materials.length != 0 || meshes.length != 0
                || instances.length != 0 || removedMeshIds.length != 0
                || removedInstanceIds.length != 0;
    }

    @Override public TextureAsset[] textures() { return textures.clone(); }
    @Override public MaterialAsset[] materials() { return materials.clone(); }
    @Override public MeshAsset[] meshes() { return meshes.clone(); }
    @Override public SceneInstance[] instances() { return instances.clone(); }
    @Override public long[] removedMeshIds() { return removedMeshIds.clone(); }
    @Override public long[] removedInstanceIds() { return removedInstanceIds.clone(); }

    public TextureAsset texture(int index) { return textures[index]; }
    public MaterialAsset material(int index) { return materials[index]; }
    public MeshAsset mesh(int index) { return meshes[index]; }
    public SceneInstance instance(int index) { return instances[index]; }
    public long removedMeshId(int index) { return removedMeshIds[index]; }
    public long removedInstanceId(int index) { return removedInstanceIds[index]; }
    public int textureCount() { return textures.length; }
    public int materialCount() { return materials.length; }
    public int meshCount() { return meshes.length; }
    public int instanceCount() { return instances.length; }
    public int removedMeshCount() { return removedMeshIds.length; }
    public int removedInstanceCount() { return removedInstanceIds.length; }
}
