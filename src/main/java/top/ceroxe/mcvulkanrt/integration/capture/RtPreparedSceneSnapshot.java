package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.Objects;
import top.ceroxe.rt.renderer.api.MaterialAsset;
import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;
import top.ceroxe.rt.renderer.api.TextureAsset;

/**
 * Self-contained immutable closure of every active final-geometry API asset.
 *
 * <p>The runtime deliberately keeps only the newest publication. Consequently this object must
 * never depend on a predecessor: every material, mesh and instance needed to validate the scene
 * is present here, while the API translator derives retirements from its own accepted ledger.</p>
 */
public record RtPreparedSceneSnapshot(
        long sceneRevision,
        long frameSequence,
        long levelEpoch,
        long resourceGeneration,
        TextureAsset[] textures,
        MaterialAsset[] materials,
        MeshAsset[] meshes,
        SceneInstance[] instances
) {
    public RtPreparedSceneSnapshot {
        if (sceneRevision <= 0L || frameSequence <= 0L || levelEpoch <= 0L
                || resourceGeneration <= 0L) {
            throw new IllegalArgumentException("prepared scene snapshot identity is invalid");
        }
        textures = owned(textures, "textures");
        materials = owned(materials, "materials");
        meshes = owned(meshes, "meshes");
        instances = owned(instances, "instances");
    }

    @Override public TextureAsset[] textures() { return textures.clone(); }
    @Override public MaterialAsset[] materials() { return materials.clone(); }
    @Override public MeshAsset[] meshes() { return meshes.clone(); }
    @Override public SceneInstance[] instances() { return instances.clone(); }

    public TextureAsset texture(int index) { return textures[index]; }
    public MaterialAsset material(int index) { return materials[index]; }
    public MeshAsset mesh(int index) { return meshes[index]; }
    public SceneInstance instance(int index) { return instances[index]; }
    public int textureCount() { return textures.length; }
    public int materialCount() { return materials.length; }
    public int meshCount() { return meshes.length; }
    public int instanceCount() { return instances.length; }

    private static <T> T[] owned(T[] values, String label) {
        T[] copy = Objects.requireNonNull(values, label).clone();
        for (T value : copy) Objects.requireNonNull(value, label + " element");
        return copy;
    }
}
