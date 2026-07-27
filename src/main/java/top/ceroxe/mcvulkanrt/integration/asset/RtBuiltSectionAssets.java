package top.ceroxe.mcvulkanrt.integration.asset;

import top.ceroxe.rt.renderer.api.MeshAsset;
import top.ceroxe.rt.renderer.api.SceneInstance;

record RtBuiltSectionAssets(MeshAsset mesh, SceneInstance instance, int quadCount) {
    RtBuiltSectionAssets {
        if (quadCount < 0) throw new IllegalArgumentException("quadCount must be non-negative");
        if ((mesh == null) != (instance == null) || (quadCount == 0) != (mesh == null)) {
            throw new IllegalArgumentException("empty and non-empty asset shapes are inconsistent");
        }
    }
}
