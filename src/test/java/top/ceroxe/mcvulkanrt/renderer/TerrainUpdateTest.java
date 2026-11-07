package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import static org.junit.jupiter.api.Assertions.*;

class TerrainUpdateTest {
    private static TerrainMesh mesh(int quads,int lightOffset,int changedByte,ChunkSectionLayer layer) {
        int count=quads*4;
        try(var buffer=new ByteBufferBuilder(count*28)) {
            long address=buffer.reserve(count*28);MemoryUtil.memSet(address,0,count*28);
            float[] xyz={0,0,0,1,0,0,1,1,0,0,1,1};
            for(int vertex=0;vertex<count;vertex++) {
                int corner=vertex%4;long p=address+vertex*28;
                for(int axis=0;axis<3;axis++)MemoryUtil.memPutFloat(p+axis*4,xyz[corner*3+axis]+(axis==0?vertex/4*2:0));
                MemoryUtil.memPutInt(p+12,0xff005500|vertex);
                MemoryUtil.memPutFloat(p+16,corner*.1f);MemoryUtil.memPutFloat(p+20,corner*.2f);
                MemoryUtil.memPutShort(p+24,(short)(lightOffset+vertex*16));MemoryUtil.memPutShort(p+26,(short)(240-lightOffset-vertex*16));
            }
            if(changedByte>=0)MemoryUtil.memPutByte(address+changedByte,(byte)(MemoryUtil.memGetByte(address+changedByte)^1));
            try(var data=new MeshData(buffer.build(),new MeshData.DrawState(DefaultVertexFormat.BLOCK,
                    count,quads*6,PrimitiveTopology.QUADS,IndexType.SHORT))) {
                return TerrainMesh.copy(data,layer);
            }
        }
    }
    private static TerrainMesh mesh(int quads,int lightOffset) {return mesh(quads,lightOffset,-1,ChunkSectionLayer.SOLID);}
    @Test void onlyExactLightmapChangesUseTheIndependentBaselineChannel() {
        var initial=mesh(1,0);var identical=mesh(1,0);var relit=mesh(1,16);
        assertEquals(MinecraftScene.TerrainUpdate.UNCHANGED,MinecraftScene.terrainUpdate(identical,initial,false));
        assertEquals(MinecraftScene.TerrainUpdate.UNCHANGED,MinecraftScene.terrainUpdate(identical,initial,true));
        assertEquals(MinecraftScene.TerrainUpdate.BASELINE,MinecraftScene.terrainUpdate(relit,initial,false));
        assertEquals(MinecraftScene.TerrainUpdate.BASELINE,MinecraftScene.terrainUpdate(relit,initial,true));
        assertFalse(MinecraftScene.TerrainUpdate.BASELINE.geometry);assertTrue(MinecraftScene.TerrainUpdate.BASELINE.baseline);
    }
    @Test void everyOtherVertexAttributeAndLayerStillPublishesGeometry() {
        var initial=mesh(1,0);
        for(int offset:new int[]{0,4,8,12,15,16,20,23}) {
            var changed=mesh(1,0,offset,ChunkSectionLayer.SOLID);
            assertEquals(MinecraftScene.TerrainUpdate.GEOMETRY,MinecraftScene.terrainUpdate(changed,initial,false),"Changed byte "+offset);
            assertEquals(MinecraftScene.TerrainUpdate.GEOMETRY_AND_BASELINE,MinecraftScene.terrainUpdate(changed,initial,true),"Changed byte "+offset);
        }
        assertEquals(MinecraftScene.TerrainUpdate.GEOMETRY,MinecraftScene.terrainUpdate(mesh(1,0,-1,ChunkSectionLayer.CUTOUT),initial,false));
    }
    @Test void explicitOverridesAreReplacedForGrowShrinkAndMissingOldCapture() {
        var small=mesh(1,0);var relit=mesh(1,16);var grown=mesh(2,32);var shrunk=mesh(1,48);
        assertEquals(MinecraftScene.TerrainUpdate.GEOMETRY,MinecraftScene.terrainUpdate(small,null,false));
        assertEquals(MinecraftScene.TerrainUpdate.BASELINE,MinecraftScene.terrainUpdate(relit,small,false));
        assertEquals(MinecraftScene.TerrainUpdate.GEOMETRY_AND_BASELINE,MinecraftScene.terrainUpdate(grown,relit,true));
        assertEquals(MinecraftScene.TerrainUpdate.GEOMETRY_AND_BASELINE,MinecraftScene.terrainUpdate(shrunk,grown,true));
        assertEquals(MinecraftScene.TerrainUpdate.GEOMETRY_AND_BASELINE,MinecraftScene.terrainUpdate(shrunk,null,true));
        assertEquals(MinecraftScene.TerrainUpdate.GEOMETRY,MinecraftScene.terrainUpdate(grown,small,false));
    }
    @Test void splitVerticesAndEveryTriangleCornerUseTheSameBaselineAsFullGeometry() {
        var source=mesh(2,32);var geometry=MeshConverter.convert(source);
        var baseline=MeshConverter.baseline(source,73);var coordinates=baseline.coordinates();
        assertEquals(73,baseline.meshId());assertTrue(geometry.vertexCount()>source.vertexCount);
        assertEquals(geometry.vertexCount()*2,coordinates.length);
        for(int vertex=0;vertex<geometry.vertexCount();vertex++) {
            int original=source.frames().sourceVertex(vertex);
            assertEquals(Math.clamp((32+original*16)/240f,0,1),coordinates[vertex*2]);
            assertEquals(Math.clamp((240-32-original*16)/240f,0,1),coordinates[vertex*2+1]);
            assertEquals(geometry.lightmapCoordinates().get(vertex*2),coordinates[vertex*2]);
            assertEquals(geometry.lightmapCoordinates().get(vertex*2+1),coordinates[vertex*2+1]);
        }
        // Material groups only reorder triangle corners downstream, never this prepared-vertex ABI.
        for(int group=0;group<2;group++)for(int corner=group*6;corner<(group+1)*6;corner++) {
            int vertex=geometry.triangleIndices().get(corner);
            assertEquals(geometry.lightmapCoordinates().get(vertex*2),coordinates[vertex*2]);
            assertEquals(geometry.lightmapCoordinates().get(vertex*2+1),coordinates[vertex*2+1]);
        }
        coordinates[0]=0;assertNotEquals(0,baseline.coordinates()[0]);
    }
    @Test void baselineOnlyPublicationsAdvanceTypedGenerationAndDoNotRetainOldLengths() {
        try(var scene=new MinecraftScene()) {
            var initial=scene.prepareAttributes();assertEquals(1,initial.generation());
            assertTrue(initial.baselines().isEmpty());assertNull(scene.prepareAttributes());
            var first=mesh(1,16);scene.queueBaseline(first,91);
            var relit=scene.prepareAttributes();assertEquals(2,relit.generation());
            assertEquals(1,relit.baselines().size());assertEquals(91,relit.baselines().getFirst().meshId());
            int firstLength=first.frames().vertexCount()*2;
            assertEquals(firstLength,relit.baselines().getFirst().coordinates().length);assertNull(scene.prepareAttributes());
            var grown=mesh(2,32);scene.queueBaseline(grown,91);
            var resized=scene.prepareAttributes();assertEquals(3,resized.generation());
            assertEquals(grown.frames().vertexCount()*2,resized.baselines().getFirst().coordinates().length);
            assertEquals(firstLength,relit.baselines().getFirst().coordinates().length,"Previous immutable publication remains valid");
            assertNull(scene.prepareAttributes());
        }
    }
}
