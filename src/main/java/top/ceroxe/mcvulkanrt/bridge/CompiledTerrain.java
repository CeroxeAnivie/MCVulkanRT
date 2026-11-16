package top.ceroxe.mcvulkanrt.bridge;

import java.util.Map;
import java.util.EnumMap;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

public interface CompiledTerrain {
    Map<ChunkSectionLayer, TerrainMesh> mcvulkanrt$meshes();
    boolean mcvulkanrt$complete();

    record Snapshot(Map<ChunkSectionLayer,TerrainMesh> meshes,boolean complete) implements CompiledTerrain {
        @Override public Map<ChunkSectionLayer,TerrainMesh> mcvulkanrt$meshes(){return meshes;}
        @Override public boolean mcvulkanrt$complete(){return complete;}
    }
    /** The native compile task owns MeshData until it publishes or cancels its result. */
    static Snapshot capture(SectionCompiler.Results results){
        try {
            var copies=new EnumMap<ChunkSectionLayer,TerrainMesh>(ChunkSectionLayer.class);
            results.renderedLayers.forEach((layer,mesh)->{
                if(!layer.translucent())copies.put(layer,TerrainMesh.copy(mesh,layer));
            });
            return new Snapshot(Map.copyOf(copies),true);
        }catch(RuntimeException failure){
            MCVulkanRTClient.LOG.warn("Unsupported compiled terrain; preserving original frame",failure);
            return new Snapshot(Map.of(),false);
        }
    }
}
