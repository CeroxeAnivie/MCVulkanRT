package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;

/** One native compile result owns one immutable RT snapshot until transfer or cancellation. */
public interface TerrainCompileSnapshot {
    void mcvulkanrt$prepareTerrain(List<OpticalMediumMesh> opticalMedia);
    void mcvulkanrt$reuseLayers(CompiledTerrain previous);
    CompiledTerrain mcvulkanrt$takeTerrain();
}
