package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import static org.junit.jupiter.api.Assertions.*;

class TerrainCompileSnapshotTest {
    @Test void compileSnapshotOwnsOpaqueGeometryBeforeNativeResultRelease(){
        var results=new SectionCompiler.Results();
        CompiledTerrain snapshot;
        try(var buffer=new ByteBufferBuilder(112)){
            long pointer=buffer.reserve(112);MemoryUtil.memSet(pointer,0,112);
            for(int vertex=0;vertex<4;vertex++){
                MemoryUtil.memPutFloat(pointer+vertex*28L,vertex==1||vertex==2?1f:0f);
                MemoryUtil.memPutFloat(pointer+vertex*28L+4,vertex>=2?1f:0f);
            }
            results.renderedLayers.put(ChunkSectionLayer.SOLID,new MeshData(buffer.build(),new MeshData.DrawState(
                    DefaultVertexFormat.BLOCK,4,6,PrimitiveTopology.QUADS,IndexType.SHORT)));
            snapshot=CompiledTerrain.capture(results);
            results.release();
        }
        assertTrue(snapshot.mcvulkanrt$complete());
        var mesh=snapshot.mcvulkanrt$meshes().get(ChunkSectionLayer.SOLID);
        assertNotNull(mesh);assertEquals(4,mesh.vertexCount);assertEquals(1,mesh.maxX);
        assertEquals(1,mesh.vertices().getFloat(16));
        assertThrows(UnsupportedOperationException.class,()->snapshot.mcvulkanrt$meshes().clear());
    }
}
