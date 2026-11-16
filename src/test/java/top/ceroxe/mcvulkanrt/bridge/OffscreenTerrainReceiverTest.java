package top.ceroxe.mcvulkanrt.bridge;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.SectionPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OffscreenTerrainReceiverTest {
    private static Field field(Class<?> type,String name)throws Exception {
        var result=type.getDeclaredField(name);result.setAccessible(true);return result;
    }
    private static Method method(String name,Class<?>... parameters)throws Exception {
        var result=OffscreenTerrain.class.getDeclaredMethod(name,parameters);result.setAccessible(true);return result;
    }
    private static TerrainMesh mesh(ChunkSectionLayer layer,float width)throws Exception {
        var ctor=TerrainMesh.class.getDeclaredConstructor(byte[].class,int[].class,int.class,ChunkSectionLayer.class,TerrainVertexFrames.Capture.class,int.class);
        ctor.setAccessible(true);var data=ByteBuffer.allocate(4*28).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<4;i++)data.putFloat(i==1||i==2?width:0).putFloat(i>=2?1:0).putFloat(0)
                .putInt(-1).putFloat(0).putFloat(0).putInt(0);
        return ctor.newInstance(data.array(),null,4,layer,null,28);
    }
    private static ShadowCasterVolume.Box bounds(TerrainFrame.Section section) {
        var mesh=section.mesh();return new ShadowCasterVolume.Box(section.x()+(double)mesh.minX,section.y()+(double)mesh.minY,section.z()+(double)mesh.minZ,
                section.x()+(double)mesh.maxX,section.y()+(double)mesh.maxY,section.z()+(double)mesh.maxZ);
    }
    private static final ShadowCasterVolume.Direction DARK=new ShadowCasterVolume.Direction(0,0,0,false);
    @SuppressWarnings({"unchecked","removal"})
    private static final class Fixture implements AutoCloseable {
        final List<String> stateNames=List.of("owner","receiverVolume","sun","moon","cachedSun","cachedMoon","previousIds","previousOrigins","previousSize","receiverRebuilds","receiverLeavesChanged");
        final java.util.HashMap<String,Object> saved=new java.util.HashMap<>();
        final Long2ObjectMap<Object> nodes=(Long2ObjectMap<Object>)field(OffscreenTerrain.class,"nodes").get(null);
        final Long2ObjectMap<TerrainFrame.Section> selection=(Long2ObjectMap<TerrainFrame.Section>)field(OffscreenTerrain.class,"receiverSelection").get(null);
        final LongSet selected=(LongSet)field(OffscreenTerrain.class,"selected").get(null);
        final LongSet receiverKeys=(LongSet)field(OffscreenTerrain.class,"selectedReceiverKeys").get(null);
        final Class<?> entryType=Class.forName("top.ceroxe.mcvulkanrt.bridge.OffscreenTerrain$Entry");
        final Object entry;
        long node=SectionPos.asLong(2,3,4);
        Fixture()throws Exception {
            assertTrue(nodes.isEmpty());assertTrue(selection.isEmpty());assertTrue(selected.isEmpty());
            for(var name:stateNames)saved.put(name,field(OffscreenTerrain.class,name).get(null));
            var unsafeType=Class.forName("sun.misc.Unsafe");var unsafe=field(unsafeType,"theUnsafe").get(null);
            var owner=unsafeType.getMethod("allocateInstance",Class.class).invoke(unsafe,RotatingSectionStorage.class);
            field(OffscreenTerrain.class,"owner").set(null,owner);field(OffscreenTerrain.class,"receiverVolume").set(null,null);
            field(OffscreenTerrain.class,"sun").set(null,DARK);field(OffscreenTerrain.class,"moon").set(null,DARK);
            field(OffscreenTerrain.class,"previousSize").setInt(null,-1);
            var ctor=entryType.getDeclaredConstructor(RenderSection.class);ctor.setAccessible(true);entry=ctor.newInstance(new Object[]{null});
            field(entryType,"x").setInt(entry,32);field(entryType,"y").setInt(entry,48);field(entryType,"z").setInt(entry,64);
            nodes.put(node,entry);
        }
        void nativeMeshes(TerrainMesh... meshes)throws Exception {field(entryType,"meshes").set(entry,meshes);}
        TerrainFrame.Section section(TerrainMesh mesh){return mesh.section(32,48,64,1);}
        long key(TerrainFrame.Section section)throws Exception {return (long)method("receiverKey",TerrainFrame.Section.class).invoke(null,section);}
        void publish(List<TerrainFrame.Section> target)throws Exception {method("rebuildReceivers",List.class).invoke(null,target);}
        boolean same(List<TerrainFrame.Section> target)throws Exception {return (boolean)method("sameSelection",List.class).invoke(null,target);}
        ShadowCasterVolume volume()throws Exception {return (ShadowCasterVolume)field(OffscreenTerrain.class,"receiverVolume").get(null);}
        void expire()throws Exception {method("expireLayerLifetimes",entryType).invoke(null,entry);}
        public void close()throws Exception {
            expire();nodes.remove(node);selection.clear();selected.clear();receiverKeys.clear();
            for(var name:stateNames)field(OffscreenTerrain.class,name).set(null,saved.get(name));
        }
    }
    @Test void sameBoundsRecompilesPublishCurrentContentWithoutInvalidatingSpatialProofs()throws Exception {
        try(var f=new Fixture()) {
            var source=mesh(ChunkSectionLayer.SOLID,1);f.nativeMeshes(source);var selected=f.section(source);f.publish(List.of(selected));
            long key=f.key(selected);assertTrue(key<0);
            var volume=f.volume();var index=new ShadowCasterVolume.CasterIndex();
            var caster=new ShadowCasterVolume.Box(32,48,64,33,49,64);var scope=index.put(1,caster);
            var proof=new ShadowCasterVolume.Certificate();volume.beginQueries();index.prepare(volume);assertTrue(volume.mayCast(caster,proof,scope));
            long epoch=volume.queryEpoch();volume.endQueries();long fullQueries=volume.proofStatistics().fullQueries();
            long updates=field(OffscreenTerrain.class,"receiverLeavesChanged").getLong(null);
            for(int compile=0;compile<512;compile++) {
                var recompiled=mesh(ChunkSectionLayer.SOLID,1);f.nativeMeshes(recompiled);var next=f.section(recompiled);
                assertFalse(f.same(List.of(next)),"A replacement source must still be published to the renderer");
                f.publish(List.of(next));assertEquals(key,f.key(next));assertEquals(1,f.selection.size());
                assertSame(next,f.selection.get(key),"The retired mesh must not remain pinned by the receiver index");
                assertTrue(f.selected.contains(recompiled.id));assertFalse(f.selected.contains(source.id));
                volume.beginQueries();index.prepare(volume);assertEquals(0,index.changedColumns());
                assertTrue(scope.unchangedSince(volume,epoch));assertTrue(volume.mayCast(caster,proof,scope));
                epoch=volume.queryEpoch();volume.endQueries();source=recompiled;
            }
            assertEquals(updates,field(OffscreenTerrain.class,"receiverLeavesChanged").getLong(null));
            assertEquals(fullQueries,volume.proofStatistics().fullQueries(),"Unchanged bounds must preserve exact positive witnesses");
        }
    }
    @Test void realBoundsChangesRemovalAndNativeSlotReuseInvalidateTheCurrentSpatialAnswer()throws Exception {
        try(var f=new Fixture()) {
            var source=mesh(ChunkSectionLayer.SOLID,1);f.nativeMeshes(source);var selected=f.section(source);f.publish(List.of(selected));
            long key=f.key(selected);var volume=f.volume();var candidate=new ShadowCasterVolume.Box(50,48,64,51,49,64);
            var proof=new ShadowCasterVolume.Certificate();volume.beginQueries();assertFalse(volume.mayCast(candidate,proof));volume.endQueries();
            var widened=mesh(ChunkSectionLayer.SOLID,4);f.nativeMeshes(widened);var next=f.section(widened);f.publish(List.of(next));
            assertEquals(key,f.key(next));volume.beginQueries();assertTrue(volume.mayCast(candidate,proof));volume.endQueries();
            f.publish(List.of());assertFalse(volume.mayCast(candidate));assertTrue(f.selection.isEmpty());
            f.publish(List.of(next));assertTrue(volume.mayCast(candidate));
            f.expire();nodesMove(f,48);var moved=widened.section(48,48,64,1);f.publish(List.of(moved));
            assertNotEquals(key,f.key(moved));assertFalse(f.selection.containsKey(key));
            assertEquals(new ShadowCasterVolume(List.of(bounds(moved)),DARK,DARK).mayCast(candidate),volume.mayCast(candidate));
        }
    }
    private static void nodesMove(Fixture f,int x)throws Exception {
        f.nodes.remove(f.node);f.node=SectionPos.asLong(x>>4,3,4);field(f.entryType,"x").setInt(f.entry,x);f.nodes.put(f.node,f.entry);
    }
    @Test void unmanagedSameOriginMeshesAndNativeLayersRemainIndependent()throws Exception {
        try(var f=new Fixture()) {
            var solid=mesh(ChunkSectionLayer.SOLID,1);var cutout=mesh(ChunkSectionLayer.CUTOUT,4);
            var customA=mesh(ChunkSectionLayer.SOLID,2);var customB=mesh(ChunkSectionLayer.SOLID,3);
            f.nativeMeshes(solid,cutout);var selected=new ArrayList<>(List.of(f.section(solid),f.section(cutout),f.section(customA),f.section(customB)));
            assertNotEquals(f.key(selected.get(0)),f.key(selected.get(1)));assertEquals(customA.id,f.key(selected.get(2)));assertEquals(customB.id,f.key(selected.get(3)));
            f.publish(selected);assertEquals(4,f.selection.size());java.util.Collections.reverse(selected);assertTrue(f.same(selected));
            selected.removeIf(section->section.mesh()==solid);f.publish(selected);assertEquals(3,f.selection.size());
            var oracle=new ShadowCasterVolume(selected.stream().map(OffscreenTerrainReceiverTest::bounds).toList(),DARK,DARK);
            var random=new java.util.Random(61219);
            for(int i=0;i<1000;i++) {
                int x=random.nextInt(100),y=random.nextInt(100),z=random.nextInt(100);
                var candidate=new ShadowCasterVolume.Box(x,y,z,x+2,y+2,z+2);
                assertEquals(oracle.mayCast(candidate),f.volume().mayCast(candidate));
            }
            // The same shared unmanaged sentinel must never join different mesh identities.
            field(OffscreenTerrain.class,"owner").set(null,null);
            assertEquals(customA.id,f.key(f.section(customA)));assertEquals(customB.id,f.key(f.section(customB)));
        }
    }
}
