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
        var vertices=ByteBuffer.allocate(4*28).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<4;i++){
            vertices.putFloat(points[i*3]).putFloat(points[i*3+1]).putFloat(points[i*3+2]);
            vertices.putInt(-1).putFloat(u).putFloat(v).putShort((short)240).putShort((short)240);
        }
        var ctor=TerrainMesh.class.getDeclaredConstructor(byte[].class,int[].class,int.class,ChunkSectionLayer.class,TerrainVertexFrames.Capture.class,int.class);
        ctor.setAccessible(true);return ctor.newInstance(vertices.array(),null,4,layer,null,28);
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
            assertSame(response,initial.hostResponse());assertEquals(31,initial.instances().getFirst().roles(),
                    "Terrain camera receivers cull backfaces; shadow rays still see both sides");
            scene.synchronize(full,null,SceneTransaction.builder(2));
            assertNull(attributes.invoke(terrain,response),"Unchanged scene publishes nothing");
            var faded=new TerrainFrame(2,true,List.of(mesh.section(0,0,0,.35f)));
            var mutation=SceneTransaction.builder(3);assertFalse(scene.synchronize(faded,null,mutation));
            assertFalse(mutation.build().hasChanges(),"Fade changes do not rebuild the scene or BLAS");
            var fade=(NativeLightingPublication)attributes.invoke(terrain,response);
            assertEquals(.35f,fade.instances().getFirst().visibility());assertEquals(31,fade.instances().getFirst().roles());
            assertNull(fade.hostResponse());
            scene.synchronize(faded,null,SceneTransaction.builder(4));
            var replacement=new NativeLightingHostResponse(new float[NativeLightingHostResponse.SAMPLES]);
            var table=(NativeLightingPublication)attributes.invoke(terrain,replacement);
            assertSame(replacement,table.hostResponse());assertTrue(table.instances().isEmpty());assertTrue(table.generation()>fade.generation());
        }finally{terrain.close();}
    }
}
