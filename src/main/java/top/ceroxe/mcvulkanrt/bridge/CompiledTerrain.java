package top.ceroxe.mcvulkanrt.bridge;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import top.ceroxe.mcvulkanrt.MCVulkanRTClient;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

public interface CompiledTerrain {
    int LAYER_COUNT=ChunkSectionLayer.values().length;
    Map<ChunkSectionLayer,TerrainMesh> mcvulkanrt$meshes();
    TerrainMesh[] mcvulkanrt$meshIndex();
    default List<OpticalMediumMesh> mcvulkanrt$opticalMedia(){return List.of();}
    default TerrainMesh mcvulkanrt$mesh(ChunkSectionLayer layer){return mcvulkanrt$meshIndex()[layer.ordinal()];}
    boolean mcvulkanrt$complete();

    record Snapshot(Map<ChunkSectionLayer,TerrainMesh> meshes,TerrainMesh[] meshIndex,
            List<OpticalMediumMesh> opticalMedia,boolean complete) implements CompiledTerrain {
        @Override public Map<ChunkSectionLayer,TerrainMesh> mcvulkanrt$meshes(){return meshes;}
        @Override public TerrainMesh[] mcvulkanrt$meshIndex(){return meshIndex;}
        @Override public List<OpticalMediumMesh> mcvulkanrt$opticalMedia(){return opticalMedia;}
        @Override public boolean mcvulkanrt$complete(){return complete;}
    }
    /** The native compile task owns MeshData until it publishes or cancels its result. */
    static Snapshot capture(SectionCompiler.Results results){
        return capture(results,List.of());
    }
    static Snapshot capture(SectionCompiler.Results results,List<OpticalMediumMesh> opticalMedia){
        try {
            var copies=new EnumMap<ChunkSectionLayer,TerrainMesh>(ChunkSectionLayer.class);
            var meshIndex=new TerrainMesh[LAYER_COUNT];
            results.renderedLayers.forEach((layer,mesh)->{
                var copy=TerrainMesh.copy(mesh,layer);
                if(copy!=null){copies.put(layer,copy);meshIndex[layer.ordinal()]=copy;}
            });
            return new Snapshot(Map.copyOf(copies),meshIndex,opticalMedia,true);
        }catch(RuntimeException failure){
            MCVulkanRTClient.LOG.warn("Unsupported compiled terrain; preserving original frame",failure);
            return new Snapshot(Map.of(),new TerrainMesh[LAYER_COUNT],List.of(),false);
        }
    }
}
