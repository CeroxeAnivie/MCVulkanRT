package top.ceroxe.mcvulkanrt.bridge;

import java.util.Map;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

public interface CompiledTerrain {
    Map<ChunkSectionLayer, TerrainMesh> mcvulkanrt$meshes();
    /** Replace only our immutable CPU capture, never Minecraft's native geometry. */
    void mcvulkanrt$retainMeshes(Map<ChunkSectionLayer, TerrainMesh> meshes);
    boolean mcvulkanrt$complete();
}
