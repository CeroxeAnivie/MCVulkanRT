package top.ceroxe.mcvulkanrt.bridge;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.SectionPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OffscreenTerrainLifetimeTest {
    private static Field field(Class<?> type,String name)throws Exception {
        var field=type.getDeclaredField(name);field.setAccessible(true);return field;
    }
    private static TerrainMesh mesh(ChunkSectionLayer layer)throws Exception {
        var ctor=TerrainMesh.class.getDeclaredConstructor(byte[].class,int[].class,int.class,ChunkSectionLayer.class,TerrainVertexFrames.Capture.class,int.class);
        ctor.setAccessible(true);
        var data=ByteBuffer.allocate(4*28).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<4;i++)data.putFloat(i==1||i==2?1:0).putFloat(i>=2?1:0).putFloat(0).putInt(-1).putFloat(0).putFloat(0).putInt(0);
        return ctor.newInstance(data.array(),null,4,layer,null,28);
    }
    @Test @SuppressWarnings({"unchecked","removal"}) void recompilationKeepsOnlyTheMatchingHiddenSlotAndLayer()throws Exception {
        Class<?> unsafeType=Class.forName("sun.misc.Unsafe");
        Object unsafe=field(unsafeType,"theUnsafe").get(null);
        Object marker=unsafeType.getMethod("allocateInstance",Class.class).invoke(unsafe,RotatingSectionStorage.class);
        var owner=field(OffscreenTerrain.class,"owner");Object previousOwner=owner.get(null);
        var nodes=(Long2ObjectMap<Object>)field(OffscreenTerrain.class,"nodes").get(null);
        long key=SectionPos.asLong(2,3,4);Object previous=nodes.get(key);
        var entryType=Class.forName("top.ceroxe.mcvulkanrt.bridge.OffscreenTerrain$Entry");
        var ctor=entryType.getDeclaredConstructor(RenderSection.class);ctor.setAccessible(true);Object entry=ctor.newInstance(new Object[]{null});
        var old=mesh(ChunkSectionLayer.SOLID);var next=mesh(ChunkSectionLayer.SOLID);
        field(entryType,"x").setInt(entry,32);field(entryType,"y").setInt(entry,48);field(entryType,"z").setInt(entry,64);
        field(entryType,"meshes").set(entry,new TerrainMesh[]{next});
        try {
            owner.set(null,marker);nodes.put(key,entry);
            assertFalse(OffscreenTerrain.retainsSource(old,32,48,64),"The retired source itself is invalid");
            assertTrue(OffscreenTerrain.retainsLayer(ChunkSectionLayer.SOLID,32,48,64),"Recompile must preserve the hidden renderer identity");
            var lifetime=OffscreenTerrain.layerLifetime(ChunkSectionLayer.SOLID,32,48,64);
            assertTrue(lifetime.retained());
            assertSame(lifetime,OffscreenTerrain.layerLifetime(ChunkSectionLayer.SOLID,32,48,64));
            var refresh=OffscreenTerrain.class.getDeclaredMethod("refreshLayerLifetimes",entryType);refresh.setAccessible(true);
            refresh.invoke(null,entry);
            assertTrue(lifetime.retained(),"Same layer recompile keeps its existing token");
            field(entryType,"incomplete").setBoolean(entry,true);field(entryType,"meshes").set(entry,new TerrainMesh[0]);
            refresh.invoke(null,entry);assertTrue(lifetime.retained(),"Incomplete native result keeps a hidden identity");
            field(entryType,"incomplete").setBoolean(entry,false);refresh.invoke(null,entry);
            assertFalse(lifetime.retained(),"Completed empty result directly expires old cache");
            field(entryType,"meshes").set(entry,new TerrainMesh[]{next});
            var reappeared=OffscreenTerrain.layerLifetime(ChunkSectionLayer.SOLID,32,48,64);
            assertTrue(reappeared.retained());assertNotSame(lifetime,reappeared);
            var expire=OffscreenTerrain.class.getDeclaredMethod("expireLayerLifetimes",entryType);expire.setAccessible(true);expire.invoke(null,entry);
            assertFalse(reappeared.retained(),"Recycled native slot must expire previously acquired tokens");

            assertFalse(OffscreenTerrain.retainsLayer(ChunkSectionLayer.CUTOUT,32,48,64));
            field(entryType,"meshes").set(entry,new TerrainMesh[0]);
            assertFalse(OffscreenTerrain.retainsLayer(ChunkSectionLayer.SOLID,32,48,64),"A completed empty layer releases its geometry");
            field(entryType,"incomplete").setBoolean(entry,true);
            assertTrue(OffscreenTerrain.retainsLayer(ChunkSectionLayer.SOLID,32,48,64),"An in-flight recompile keeps only a hidden bounded identity");
            field(entryType,"x").setInt(entry,48);
            assertFalse(OffscreenTerrain.retainsLayer(ChunkSectionLayer.SOLID,32,48,64),"A recycled slot must not retain the old location");
            nodes.remove(key);
            assertFalse(OffscreenTerrain.retainsLayer(ChunkSectionLayer.SOLID,32,48,64),"Departed slots release their cache");
        } finally {
            if(previous==null)nodes.remove(key);else nodes.put(key,previous);owner.set(null,previousOwner);
        }
    }
    @Test void dirtyNodesAreCoalescedWithoutLosingNoticesAfterDetach()throws Exception {
        var queue=new OffscreenTerrain.DirtySections<Object>();var tracker=new Object();var stale=new Object();
        long a=SectionPos.asLong(2,-3,4),b=SectionPos.asLong(2,5,4);
        for(int i=0;i<10000;i++){queue.add(tracker,a);queue.add(tracker,b);queue.add(stale,a);}
        var detached=queue.take(tracker);assertEquals(2,detached.size());assertTrue(detached.contains(a));assertTrue(detached.contains(b));
        assertNull(queue.take(stale));
        var writer=new Thread(()->{for(int i=0;i<1000;i++)queue.add(tracker,SectionPos.asLong(3,i-500,4));});
        writer.start();writer.join();
        var next=queue.take(tracker);assertEquals(1000,next.size());assertEquals(2,detached.size());
        assertNull(queue.take(tracker));queue.add(tracker,a);queue.clear();assertNull(queue.take(tracker));
    }

    @Test void readinessWakePreservesSlotOrderAfterRotationAndIgnoresOtherSlots() {
        var oldColumn=new OffscreenTerrain.CompileColumn();
        var nextColumn=new OffscreenTerrain.CompileColumn();
        var slots=new OffscreenTerrain.Entry[70];
        for(int i=0;i<slots.length;i++)oldColumn.add(slots[i]=new OffscreenTerrain.Entry(null));
        oldColumn.waiting.set(3);oldColumn.waiting.set(12);oldColumn.waiting.set(64);oldColumn.waiting.set(69);

        // Rotation wakes the moving entry (12) and swap-removes the last slot (69).
        oldColumn.waiting.clear(12);
        oldColumn.remove(slots[12]);nextColumn.add(slots[12]);
        var order=new java.util.ArrayList<OffscreenTerrain.Entry>();
        assertEquals(3,oldColumn.wakeWaiting(entry->{order.add(entry);oldColumn.waiting.clear(entry.columnIndex);}));
        assertEquals(java.util.List.of(slots[3],slots[69],slots[64]),order);
        assertEquals(0,oldColumn.wakeWaiting(order::add));
        assertEquals(0,nextColumn.wakeWaiting(order::add));

        // Moving an idle last slot back into the middle must not inherit the old bit.
        oldColumn.waiting.set(3);
        oldColumn.waiting.clear(3);
        oldColumn.remove(slots[3]);nextColumn.add(slots[3]);
        assertFalse(oldColumn.waiting.get(3));
        assertTrue(nextColumn.waiting.isEmpty());
    }
    @Test void concurrentDirtyWritersAndDrainsDeliverEveryUniqueNode()throws Exception {
        var queue=new OffscreenTerrain.DirtySections<Object>();var tracker=new Object();
        var received=new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        var writers=new Thread[3];
        for(int worker=0;worker<writers.length;worker++){
            final int x=worker;
            writers[worker]=new Thread(()->{for(int y=0;y<2000;y++)queue.add(tracker,SectionPos.asLong(x,y-1000,7));});
            writers[worker].start();
        }
        boolean alive;
        do{var pending=queue.take(tracker);if(pending!=null)received.addAll(pending);
            alive=false;for(var writer:writers)alive|=writer.isAlive();
        }while(alive);
        for(var writer:writers)writer.join();
        var tail=queue.take(tracker);if(tail!=null)received.addAll(tail);
        assertEquals(6000,received.size());
    }

}
