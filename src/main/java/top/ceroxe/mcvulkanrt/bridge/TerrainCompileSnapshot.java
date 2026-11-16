package top.ceroxe.mcvulkanrt.bridge;

/** One native compile result owns one immutable RT snapshot until transfer or cancellation. */
public interface TerrainCompileSnapshot {
    void mcvulkanrt$prepareTerrain();
    CompiledTerrain mcvulkanrt$takeTerrain();
}
