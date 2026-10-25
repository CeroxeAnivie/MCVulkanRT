package top.ceroxe.mcvulkanrt.bridge;

import java.util.Map;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

public interface CompiledTerrain {
    Map<ChunkSectionLayer, TerrainMesh> mcvulkanrt$meshes();
    boolean mcvulkanrt$complete();
}
