package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;

record RtBuiltSectionAssets(
        MeshAsset mesh,
        SceneInstance instance,
        int quadCount,
        long retainedMeshBytes
) {
    RtBuiltSectionAssets {
        if (quadCount < 0 || retainedMeshBytes < 0L) {
            throw new IllegalArgumentException("built Section mesh counters must be non-negative");
        }
        if ((mesh == null) != (instance == null) || (quadCount == 0) != (mesh == null)) {
            throw new IllegalArgumentException("empty and non-empty asset shapes are inconsistent");
        }
        if ((quadCount == 0) != (retainedMeshBytes == 0L)) {
            throw new IllegalArgumentException("built Section mesh byte accounting is inconsistent");
        }
    }
}
