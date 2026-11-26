package top.ceroxe.mcvulkanrt.bridge;

import java.lang.reflect.*;
import java.nio.*;
import java.util.*;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResidentTerrainPublicationTest {
    private static Field field(Class<?> type,String name)throws Exception{var f=type.getDeclaredField(name);f.setAccessible(true);return f;}
    private static TerrainMesh mesh()throws Exception{
        var c=TerrainMesh.class.getDeclaredConstructor(byte[].class,int[].class,int.class,ChunkSectionLayer.class,TerrainVertexFrames.Capture.class,int.class);c.setAccessible(true);
        var b=ByteBuffer.allocate(4*28).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<4;i++)b.putFloat(i==1||i==2?1:0).putFloat(i>=2?1:0).putFloat(0).putInt(-1).putFloat(0).putFloat(0).putInt(0);
        return c.newInstance(b.array(),null,4,ChunkSectionLayer.SOLID,null,28);
    }
    @SuppressWarnings("unchecked")
    @Test void rotatedSlotsPublishOneAtomicDeltaAndFadesDoNotLoseOffscreenGeometry()throws Exception{
        var t=OffscreenTerrain.class;var entryType=Class.forName(t.getName()+"$Entry");
        var ctor=entryType.getDeclaredConstructor(RenderSection.class);ctor.setAccessible(true);
        var a=ctor.newInstance(new Object[]{null});var b=ctor.newInstance(new Object[]{null});
        var dirty=(Map<Object,Boolean>)field(t,"residentDirty").get(null);
        var nodes=(ResidentSections)field(t,"residentNodes").get(null);
        assertTrue(dirty.isEmpty());assertTrue(nodes.snapshot().isEmpty());
        var saved=new HashMap<String,Object>();
        for(var name:List.of("residentOwner","residentRevision","residentDelta","residentVisibleSections","previousFades"))saved.put(name,field(t,name).get(null));
        var one=mesh();var two=mesh();field(entryType,"meshes").set(a,new TerrainMesh[]{one});field(entryType,"meshes").set(b,new TerrainMesh[]{two});
        field(entryType,"x").setInt(b,16);
        try{
            dirty.put(a,true);dirty.put(b,true);
            var first=OffscreenTerrain.residentFrame(1,true,List.of());assertEquals(2,first.sections().size());assertEquals(2,first.sceneDelta().upserts().size());
            var stable=OffscreenTerrain.residentFrame(2,true,List.of());assertSame(first.sections(),stable.sections());assertSame(first.sceneDelta(),stable.sceneDelta());
            field(entryType,"x").setInt(a,16);field(entryType,"x").setInt(b,0);dirty.put(a,true);dirty.put(b,true);
            var swap=OffscreenTerrain.residentFrame(3,true,List.of());assertEquals(2,swap.sections().size());assertTrue(swap.sceneDelta().removals().isEmpty());
            assertSame(two,nodes.get(new TerrainFrame.Location(0,0,0,ChunkSectionLayer.SOLID)).mesh());
            assertTrue(first.sections().stream().anyMatch(s->s.x()==0&&s.mesh()==one));
            var faded=OffscreenTerrain.residentFrame(4,true,List.of(one.section(16,0,0,.25f)));
            assertEquals(1,faded.sceneDelta().upserts().size());assertEquals(.25f,faded.sceneDelta().upserts().getFirst().visibility());
            var restored=OffscreenTerrain.residentFrame(5,true,List.of());assertEquals(2,restored.sections().size());
            assertEquals(1,restored.sceneDelta().upserts().getFirst().visibility());
            field(entryType,"meshes").set(a,new TerrainMesh[0]);dirty.put(a,true);
            var removed=OffscreenTerrain.residentFrame(6,true,List.of());assertEquals(1,removed.sections().size());assertEquals(1,removed.sceneDelta().removals().size());
        }finally{dirty.clear();nodes.clear();for(var item:saved.entrySet())field(t,item.getKey()).set(null,item.getValue());}
    }
}
