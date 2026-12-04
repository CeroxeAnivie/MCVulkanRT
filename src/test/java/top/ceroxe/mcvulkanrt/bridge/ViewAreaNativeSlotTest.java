package top.ceroxe.mcvulkanrt.bridge;

import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.*;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.Medium;
import top.ceroxe.rt.renderer.api.Rgb;
import static org.junit.jupiter.api.Assertions.*;

class ViewAreaNativeSlotTest {
    private static final class World extends ClientLevel {
        LevelChunk chunk;
        private World(){super(null,null,null,null,0,0,null,false,0,0);}
        @Override public ChunkAccess getChunk(int x,int z,ChunkStatus status,boolean load){
            assertFalse(load);return chunk;
        }
    }
    record Content(TerrainMesh terrain,List<OpticalMediumMesh> media) implements SectionMesh,CompiledTerrain {
        public boolean facesCanSeeEachother(Direction a,Direction b){return true;}
        public boolean mcvulkanrt$complete(){return true;}
        public Map<ChunkSectionLayer,TerrainMesh> mcvulkanrt$meshes(){return Map.of(terrain.layer,terrain);}
        public TerrainMesh[] mcvulkanrt$meshIndex(){return new TerrainMesh[]{terrain};}
        public List<OpticalMediumMesh> mcvulkanrt$opticalMedia(){return media;}
    }
    private static <T> T uninitialized(Class<T> type)throws Exception{
        var unsafe=Class.forName("sun.misc.Unsafe");var field=unsafe.getDeclaredField("theUnsafe");field.setAccessible(true);
        return type.cast(unsafe.getMethod("allocateInstance",Class.class).invoke(field.get(null),type));
    }
    private static void setDispatcherField(SectionRenderDispatcher dispatcher,String name,Object value)throws Exception{
        var field=SectionRenderDispatcher.class.getDeclaredField(name);field.setAccessible(true);field.set(dispatcher,value);
    }
    static RotatingSectionStorage<RenderSection> oneSlot() throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();net.minecraft.server.Bootstrap.bootStrap();
        var dispatcher=uninitialized(SectionRenderDispatcher.class);
        setDispatcherField(dispatcher,"copyLock",new ReentrantLock());setDispatcherField(dispatcher,"chunkUberBuffers",Map.of());
        return new RotatingSectionStorage<RenderSection>(0,0,0,(index,key)->dispatcher.new RenderSection(index,key));
    }
    record CompiledSlot(CompiledTerrain.Snapshot snapshot) implements SectionMesh,CompiledTerrain {
        public boolean facesCanSeeEachother(Direction a,Direction b){return true;}
        public boolean mcvulkanrt$complete(){return true;}
        public Map<ChunkSectionLayer,TerrainMesh> mcvulkanrt$meshes(){return snapshot.meshes();}
        public TerrainMesh[] mcvulkanrt$meshIndex(){return snapshot.meshIndex();}
        public List<OpticalMediumMesh> mcvulkanrt$opticalMedia(){return snapshot.opticalMedia();}
    }
    private static CompiledTerrain.Snapshot capture(int tint,boolean includeCutout,List<OpticalMediumMesh> media){
        var result=new SectionCompiler.Results();
        try(var buffers=new com.mojang.blaze3d.vertex.ByteBufferBuilder(224)){
            for(var layer:List.of(ChunkSectionLayer.SOLID,ChunkSectionLayer.CUTOUT)){
                if(layer==ChunkSectionLayer.CUTOUT&&!includeCutout)continue;
                long p=buffers.reserve(112);org.lwjgl.system.MemoryUtil.memSet(p,0,112);
                org.lwjgl.system.MemoryUtil.memPutInt(p+12,layer==ChunkSectionLayer.SOLID?tint:-1);
                result.renderedLayers.put(layer,new com.mojang.blaze3d.vertex.MeshData(buffers.build(),
                        new com.mojang.blaze3d.vertex.MeshData.DrawState(com.mojang.blaze3d.vertex.DefaultVertexFormat.BLOCK,
                        4,6,com.mojang.blaze3d.PrimitiveTopology.QUADS,com.mojang.blaze3d.IndexType.SHORT)));
            }
            try{return CompiledTerrain.capture(result,media);}finally{result.release();}
        }
    }
    private static OpticalMediumMesh water(float width){
        return new OpticalMediumMesh("water",new Medium(new Rgb(.02f,.01f,.005f),1.333f),
                new float[]{0,0,0,width,0,0,0,1,0,0,0,1},new int[]{0,2,1,0,1,3,0,3,2,1,2,3});
    }
    @Test void recompilePublishesOnlyActualLayerAndBoundaryChanges()throws Exception{
        var storage=oneSlot();var slot=storage.iterator().next();
        var first=capture(-1,true,List.of(water(1)));
        slot.sectionMesh.set(new CompiledSlot(first));OffscreenTerrain.own(storage,null);
        try{
            var before=OffscreenTerrain.residentFrame(1,true,List.of());
            var same=capture(-1,true,List.of(water(1))).sharingUnchangedLayers(first);
            slot.sectionMesh.set(new CompiledSlot(same));OffscreenTerrain.changed(slot);
            var idle=OffscreenTerrain.residentFrame(2,true,List.of());
            assertSame(before.sceneDelta(),idle.sceneDelta());assertSame(before.sections(),idle.sections());
            assertSame(before.optics(),idle.optics());
            var changed=capture(0xff102030,true,List.of(water(2))).sharingUnchangedLayers(same);
            slot.sectionMesh.set(new CompiledSlot(changed));OffscreenTerrain.changed(slot);
            var partial=OffscreenTerrain.residentFrame(3,true,List.of());
            assertEquals(1,partial.sceneDelta().upserts().size());assertEquals(ChunkSectionLayer.SOLID,partial.sceneDelta().upserts().getFirst().mesh().layer);
            assertEquals(1,partial.optics().upserts().size());assertNotSame(idle.optics(),partial.optics());
            var removed=capture(0xff102030,false,List.of()).sharingUnchangedLayers(changed);
            slot.sectionMesh.set(new CompiledSlot(removed));OffscreenTerrain.changed(slot);
            var after=OffscreenTerrain.residentFrame(4,true,List.of());
            assertEquals(0,after.sceneDelta().upserts().size());assertEquals(ChunkSectionLayer.CUTOUT,after.sceneDelta().removals().getFirst().layer());
            assertEquals(List.of(0L),after.optics().removals());assertEquals(2,before.sections().size());
        }finally{OffscreenTerrain.release(storage);}
    }
    @Test void realSlotResetAndRotationPublishDifferentTerrainAndOpticalRemovals()throws Exception{
        var storage=oneSlot();
        var world=uninitialized(World.class);world.chunk=uninitialized(LevelChunk.class);
        var slot=storage.iterator().next();
        var water=new OpticalMediumMesh("water",new Medium(new Rgb(.02f,.01f,.005f),1.333f),
                new float[]{0,0,0,1,0,0,0,1,0,0,0,1},new int[]{0,2,1,0,1,3,0,3,2,1,2,3});
        slot.sectionMesh.set(new Content(ResidentTerrainPublicationTest.mesh(),List.of(water)));
        long east=SectionPos.asLong(1,0,0);
        OffscreenTerrain.own(storage,world);
        try{
            assertEquals(1,OffscreenTerrain.residentFrame(1,true,List.of()).sections().size());
            // Plain JUnit does not weave mixins. Invoke the actual two hooks around vanilla's own reset/move.
            OffscreenTerrain.moving(slot, east);
            storage.repositionCenter(SectionPos.of(1, 0, 0));
            OffscreenTerrain.changed(slot);
            var leave=OffscreenTerrain.residentFrame(2,true,List.of());var ticket=leave.sceneDelta().rotations().get(0L);
            assertNotNull(ticket);assertTrue(ticket.pending());assertSame(ticket,leave.optics().rotations().get(0L));
            assertEquals(1,leave.sceneDelta().removals().size());assertEquals(List.of(0L),leave.optics().removals());
            OffscreenTerrain.moving(slot, 0);
            storage.repositionCenter(SectionPos.of(0, 0, 0));
            OffscreenTerrain.changed(slot);
            var incomplete=OffscreenTerrain.residentFrame(3,true,List.of());assertTrue(incomplete.sections().isEmpty());assertTrue(ticket.pending());
            var fresh=ResidentTerrainPublicationTest.mesh();slot.sectionMesh.set(new Content(fresh,List.of(water)));OffscreenTerrain.changed(slot);
            var wake=OffscreenTerrain.residentFrame(4,true,List.of());assertTrue(ticket.returned());assertSame(ticket,wake.sceneDelta().rotations().get(0L));
            assertSame(ticket,wake.optics().rotations().get(0L));assertSame(fresh,wake.sceneDelta().upserts().getFirst().mesh());
            // An explicit reset preceding the rotation, coalesced into one drain, must remain a deletion.
            slot.reset();OffscreenTerrain.changed(slot);OffscreenTerrain.moving(slot,east);
            storage.repositionCenter(SectionPos.of(1, 0, 0));
            OffscreenTerrain.changed(slot);
            var deletion=OffscreenTerrain.residentFrame(5,true,List.of());assertTrue(deletion.sceneDelta().rotations().isEmpty());
            assertTrue(deletion.optics().rotations().isEmpty());assertEquals(1,deletion.sceneDelta().removals().size());assertEquals(List.of(0L),deletion.optics().removals());
        }finally{OffscreenTerrain.release(storage);}
    }
}
