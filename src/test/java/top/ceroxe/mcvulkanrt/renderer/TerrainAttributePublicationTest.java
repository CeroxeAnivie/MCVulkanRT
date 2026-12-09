package top.ceroxe.mcvulkanrt.renderer;

import java.lang.reflect.Field;
import java.nio.*;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

class TerrainAttributePublicationTest {
    private static Field field(Class<?> type,String name)throws Exception{
        var field=type.getDeclaredField(name);field.setAccessible(true);return field;
    }
    static TerrainMesh mesh(float x)throws Exception{
        return mesh(x,ChunkSectionLayer.SOLID);
    }
    static TerrainMesh mesh(float x,ChunkSectionLayer layer)throws Exception{
        return quad(layer,new float[]{x,0,0,x+1,0,0,x+1,1,0,x,1,0},0,0);
    }
    static TerrainMesh quad(ChunkSectionLayer layer,float[] points,float u,float v)throws Exception{
        return quad(layer,points,u,v,240);
    }
    private static TerrainMesh quad(ChunkSectionLayer layer,float[] points,float u,float v,int blockLight)throws Exception{
        var vertices=ByteBuffer.allocate(4*28).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<4;i++){
            vertices.putFloat(points[i*3]).putFloat(points[i*3+1]).putFloat(points[i*3+2]);
            vertices.putInt(-1).putFloat(u).putFloat(v).putShort((short)blockLight).putShort((short)240);
        }
        var ctor=TerrainMesh.class.getDeclaredConstructor(byte[].class,int[].class,int.class,ChunkSectionLayer.class,TerrainVertexFrames.Capture.class,int.class);
        ctor.setAccessible(true);return ctor.newInstance(vertices.array(),null,4,layer,null,28);
    }
    private static CompiledTerrain.Snapshot compile(TerrainMesh mesh){
        var index=new TerrainMesh[CompiledTerrain.LAYER_COUNT];index[mesh.layer.ordinal()]=mesh;
        return new CompiledTerrain.Snapshot(java.util.Map.of(mesh.layer,mesh),index,List.of(),true);
    }
    @Test void relitSectionPublishesOnlyItsMeshLightmapAndMaterialEditsInvalidateTheProof()throws Exception{
        var scene=new RetainedTerrainScene();var layer=ChunkSectionLayer.SOLID;
        float[] pos={0,0,0,1,0,0,1,1,0,0,1,0};
        var a=quad(layer,pos,0,0,32);var b=quad(layer,pos,0,0,80);
        var first=SceneTransaction.builder(1);
        scene.synchronize(new TerrainFrame(1,true,List.of(a.section(0,0,0,1))),null,first);
        var original=first.build().upserts().meshes().getFirst();
        compile(b).sharingUnchangedLayers(compile(a));assertTrue(b.relights(a.id));
        var edit=SceneTransaction.builder(2);
        scene.synchronize(new TerrainFrame(2,true,List.of(b.section(0,0,0,1))),null,edit);
        var updates=edit.build().upserts();assertTrue(updates.instances().isEmpty());
        var relit=updates.meshes().getFirst();assertEquals(original.id(),relit.id());
        assertTrue(relit.sharesNonLightmapChannels(original));
        assertEquals(80/240f,relit.lightmapCoordinates().get(0));assertEquals(32/240f,original.lightmapCoordinates().get(0));
        var next=quad(layer,pos,Math.nextUp(0f),0,96);
        compile(next).sharingUnchangedLayers(compile(b));assertFalse(next.relights(b.id));
        var moved=quad(layer,new float[]{0,0,0,2,0,0,1,1,0,0,1,0},0,0,96);
        compile(moved).sharingUnchangedLayers(compile(b));assertFalse(moved.relights(b.id));
        assertThrows(IllegalArgumentException.class,()->relit.withAdoptedLightmap(original.id(),new float[1]));
        assertThrows(IllegalArgumentException.class,()->relit.withAdoptedLightmap(-1,new float[0]));
        var invalid=new float[8];invalid[3]=Float.NaN;
        assertThrows(IllegalArgumentException.class,()->relit.withAdoptedLightmap(original.id(),invalid));
    }
    @Test void fadeDeltasRetainHostTableAndRealHostChangesStillPublish()throws Exception{
        var terrain=new TerrainRenderer(Path.of("build/test-runtime"));
        try{
            var scene=(RetainedTerrainScene)field(TerrainRenderer.class,"scene").get(terrain);
            var attributes=TerrainRenderer.class.getDeclaredMethod("attributes",NativeLightingHostResponse.class);attributes.setAccessible(true);
            var mesh=mesh(0);var response=new NativeLightingHostResponse(new float[NativeLightingHostResponse.SAMPLES]);
            var full=new TerrainFrame(1,true,List.of(mesh.section(0,0,0,1)));
            scene.synchronize(full,null,SceneTransaction.builder(1));
            var initial=(NativeLightingPublication)attributes.invoke(terrain,response);
            assertSame(response,initial.hostResponse());assertEquals(31|NativeLightingPublication.Instance.FULL_OPAQUE_COVERAGE,initial.instances().getFirst().roles(),
                    "Terrain camera receivers cull backfaces; shadow rays still see both sides");
            scene.synchronize(full,null,SceneTransaction.builder(2));
            assertNull(attributes.invoke(terrain,response),"Unchanged scene publishes nothing");
            var faded=new TerrainFrame(2,true,List.of(mesh.section(0,0,0,.35f)));
            var mutation=SceneTransaction.builder(3);assertFalse(scene.synchronize(faded,null,mutation));
            assertFalse(mutation.build().hasChanges(),"Fade changes do not rebuild the scene or BLAS");
            var fade=(NativeLightingPublication)attributes.invoke(terrain,response);
            assertEquals(.35f,fade.instances().getFirst().visibility());assertEquals(initial.instances().getFirst().roles(),fade.instances().getFirst().roles());
            assertNull(fade.hostResponse());
            scene.synchronize(faded,null,SceneTransaction.builder(4));
            var replacement=new NativeLightingHostResponse(new float[NativeLightingHostResponse.SAMPLES]);
            var table=(NativeLightingPublication)attributes.invoke(terrain,replacement);
            assertSame(replacement,table.hostResponse());assertTrue(table.instances().isEmpty());assertTrue(table.generation()>fade.generation());
        }finally{terrain.close();}
    }
}
