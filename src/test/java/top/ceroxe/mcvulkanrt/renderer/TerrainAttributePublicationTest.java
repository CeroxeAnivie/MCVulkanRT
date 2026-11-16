package top.ceroxe.mcvulkanrt.renderer;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.MinecraftLighting;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.mcvulkanrt.bridge.TerrainMesh;
import top.ceroxe.mcvulkanrt.bridge.TerrainVertexFrames;
import top.ceroxe.rt.renderer.api.NativeLightingHostResponse;
import top.ceroxe.rt.renderer.api.NativeLightingPublication;
import top.ceroxe.rt.renderer.api.ResourceData;
import static org.junit.jupiter.api.Assertions.*;

class TerrainAttributePublicationTest {
    private static Field field(Class<?> type,String name)throws Exception {
        var field=type.getDeclaredField(name);field.setAccessible(true);return field;
    }
    private static ResourceData visibility(float value) {
        var bytes=ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);bytes.putFloat(value).flip();
        return new ResourceData(bytes);
    }
    @SuppressWarnings("unchecked")
    @Test void roleChangesRetainHostTableAndRealHostChangesStillPublish()throws Exception {
        var responseField=field(MinecraftLighting.class,"hostResponse");var previous=responseField.get(null);
        var terrain=new TerrainRenderer();
        try {
            var constructor=TerrainMesh.class.getDeclaredConstructor(byte[].class,int[].class,int.class,ChunkSectionLayer.class,TerrainVertexFrames.Capture.class,int.class);
            constructor.setAccessible(true);
            var mesh=constructor.newInstance(new byte[4*28],null,4,ChunkSectionLayer.SOLID,null,28);
            var residentType=Class.forName(TerrainRenderer.class.getName()+"$ResidentMesh");
            var residentConstructor=residentType.getDeclaredConstructor(TerrainFrame.Section.class,residentType,int.class);
            residentConstructor.setAccessible(true);
            var resident=residentConstructor.newInstance(new TerrainFrame.Section(mesh,0,0,0,1),null,0);
            field(residentType,"active").setBoolean(resident,true);
            ((Long2ObjectMap<Object>)field(TerrainRenderer.class,"resident").get(terrain)).put(mesh.id,resident);
            var attributes=TerrainRenderer.class.getDeclaredMethod("attributes",ResourceData.class);attributes.setAccessible(true);
            var response=new NativeLightingHostResponse(new float[NativeLightingHostResponse.SAMPLES]);responseField.set(null,response);
            var visible=visibility(1);
            var initial=(NativeLightingPublication)attributes.invoke(terrain,visible);
            assertSame(response,initial.hostResponse());assertEquals(23,initial.instances().getFirst().roles());
            assertNull(attributes.invoke(terrain,visible),"Unchanged inputs produce no native publication");
            var shadow=visibility(-1);
            var roles=(NativeLightingPublication)attributes.invoke(terrain,shadow);
            assertEquals(22,roles.instances().getFirst().roles());
            assertNull(roles.hostResponse(),"A role delta retains the published table instead of uploading it again");
            var hidden=(NativeLightingPublication)attributes.invoke(terrain,visibility(-2));
            assertEquals(0,hidden.instances().getFirst().roles());assertEquals(0,hidden.instances().getFirst().visibility());
            var restored=(NativeLightingPublication)attributes.invoke(terrain,shadow);
            assertEquals(roles.instances().getFirst(),restored.instances().getFirst(),"A retained identity restores its exact current roles");
            var changed=new NativeLightingHostResponse(new float[NativeLightingHostResponse.SAMPLES]);responseField.set(null,changed);
            var table=(NativeLightingPublication)attributes.invoke(terrain,shadow);
            assertSame(changed,table.hostResponse());assertTrue(table.instances().isEmpty());
            assertTrue(table.generation()>roles.generation());
        } finally {responseField.set(null,previous);terrain.close();}
    }
}
