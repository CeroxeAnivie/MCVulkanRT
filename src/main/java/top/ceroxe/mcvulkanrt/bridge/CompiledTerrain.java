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

        /** Called by the compile task before publication, never under the upload lock. */
        public Snapshot sharingUnchangedLayers(CompiledTerrain old){
            if(!complete||!old.mcvulkanrt$complete())return this;
            var oldLayers=old.mcvulkanrt$meshes();
            var previousMedia=old.mcvulkanrt$opticalMedia();
            boolean sameMedia=opticalMedia.size()==previousMedia.size();
            for(int i=0;sameMedia&&i<opticalMedia.size();i++)sameMedia=opticalMedia.get(i).sameBoundary(previousMedia.get(i));
            var media=sameMedia?previousMedia:opticalMedia;
            // Layer count is bounded by the native enum. Only a mixed old/new result needs a new index.
            int matches=0;
            for(var layer:meshes.entrySet()){
                var source=layer.getValue();var prior=oldLayers.get(layer.getKey());
                if(source.sameCapturedInputs(prior))matches|=1<<layer.getKey().ordinal();
                else source.classifyRelight(prior);
            }
            if(Integer.bitCount(matches)==meshes.size()&&meshes.size()==oldLayers.size())
                return new Snapshot(oldLayers,old.mcvulkanrt$meshIndex(),media,true);
            if(matches==0)return media==opticalMedia?this:new Snapshot(meshes,meshIndex,media,true);
            var layers=new EnumMap<ChunkSectionLayer,TerrainMesh>(ChunkSectionLayer.class);
            var index=meshIndex.clone();
            for(var entry:meshes.entrySet()){
                var layer=entry.getKey();int slot=layer.ordinal();
                if((matches&(1<<slot))!=0)index[slot]=oldLayers.get(layer);
                layers.put(layer,index[slot]);
            }
            return new Snapshot(Map.copyOf(layers),index,media,true);
        }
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
