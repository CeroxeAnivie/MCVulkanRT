package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.TerrainFrame;
import top.ceroxe.mcvulkanrt.bridge.ViewAreaDepartures.Ticket;
import top.ceroxe.mcvulkanrt.bridge.ViewAreaRotationFixture;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import static org.junit.jupiter.api.Assertions.*;
import static top.ceroxe.rt.renderer.api.NativeLightingPublication.Instance.DIELECTRIC_BOUNDARY;
import static top.ceroxe.rt.renderer.api.NativeLightingPublication.Instance.FULL_OPAQUE_COVERAGE;

class ViewAreaSceneLifecycleTest {
    private final RetainedTerrainScene terrain=new RetainedTerrainScene();
    private final OpticalTerrainScene optics=new OpticalTerrainScene();
    private final ViewAreaRotationFixture view=new ViewAreaRotationFixture();
    private final Object owner=new Object();
    private int revision;
    private TerrainFrame frame;
    private TerrainFrame.Location location;

    private SceneTransaction publish(Integer offset,Map<Long,Ticket> rotations)throws Exception{
        var solid=offset==null?List.<TerrainFrame.Section>of():List.of(TerrainAttributePublicationTest.mesh(offset).section(0,0,0,1));
        var water=offset==null?List.<TerrainFrame.OpticalSection>of():List.of(new TerrainFrame.OpticalSection(0,0,0,List.of(OpticalTerrainSceneTest.waterBox(offset))));
        if(!solid.isEmpty())location=solid.getFirst().location();
        int previous=revision++;
        var delta=new TerrainFrame.SceneDelta(owner,revision,previous,solid,offset==null?List.of(location):List.of(),rotations);
        var media=new TerrainFrame.OpticalSections(owner,revision,previous,water,water,offset==null?List.of(0L):List.of(),rotations);
        frame=new TerrainFrame(revision,true,solid,delta,media);return synchronize();
    }
    private SceneTransaction synchronize(){
        var transaction=SceneTransaction.builder(revision);
        terrain.synchronize(frame,null,transaction);optics.synchronize(frame.optics(),transaction,false);
        return transaction.build();
    }
    @Test void sameContentRoundTripsChangeOnlyRolesAndEditedContentReplacesBothMeshes()throws Exception{
        publish(0,Map.of());long raster=terrain.attributes().getFirst().id(),water=optics.attributes().getFirst().id();
        for(int i=0;i<8;i++){
            assertFalse(publish(null,view.leave(0)).hasChanges());
            assertEquals(0,terrain.attributes().getFirst().roles());assertEquals(0,optics.attributes().getFirst().roles());
            assertEquals(0,terrain.attributes().getFirst().visibility());assertEquals(0,optics.attributes().getFirst().visibility());
            assertNull(terrain.lightRange());assertTrue(optics.containingInstances(.5,.5,.5).isEmpty());
            assertTrue(terrain.parkedBytes()>0);assertTrue(optics.parkedBytes()>0);
            assertTrue(view.incomplete().isEmpty());assertFalse(synchronize().hasChanges());
            assertTrue(terrain.attributes().isEmpty());assertTrue(optics.attributes().isEmpty());
            boolean edited=i==7;var returned=publish(edited?2:0,view.complete());
            assertEquals(edited?2:0,returned.upserts().meshes().size());assertFalse(returned.removals().hasChanges());
            // The edited raster mesh keeps the same binding and transform. Only
            // the optical boundary republishes its instance on this wake.
            assertEquals(edited?List.of(water):List.of(),returned.upserts().instances().stream().map(instance->instance.id()).toList());
            assertEquals(raster,terrain.attributes().getFirst().id());assertEquals(31|FULL_OPAQUE_COVERAGE,terrain.attributes().getFirst().roles());
            assertEquals(water,optics.attributes().getFirst().id());assertEquals(DIELECTRIC_BOUNDARY,optics.attributes().getFirst().roles());
            assertNotNull(terrain.lightRange());assertEquals(0,terrain.parkedBytes());assertEquals(0,optics.parkedBytes());
            assertEquals(List.of(water),optics.containingInstances(edited?2.5:.5,.5,.5));
            if(edited)assertTrue(optics.containingInstances(.5,.5,.5).isEmpty());
        }
        assertEquals(7,terrain.exactSourceWakes());
    }
    @Test void returnOf102LayersValidates97ParkedCopiesInBulkAndBuildsFiveNewInstances()throws Exception{
        var original=new java.util.ArrayList<TerrainFrame.Section>();var rebuilt=new java.util.ArrayList<TerrainFrame.Section>();
        var rotations=new java.util.HashMap<Long,Ticket>();
        for(int i=0;i<102;i++){
            var a=TerrainAttributePublicationTest.mesh(i).section(16*i,0,0,1);original.add(a);
            rebuilt.add(TerrainAttributePublicationTest.mesh(i).section(16*i,0,0,1));
            if(i<97)rotations.putAll(view.leave(a.location().sectionKey()));
        }
        var initial=new TerrainFrame(1,true,original,new TerrainFrame.SceneDelta(owner,1,0,original,List.of()));
        terrain.synchronize(initial,null,SceneTransaction.builder(1));
        var leave=new TerrainFrame(2,true,List.of(),new TerrainFrame.SceneDelta(owner,2,1,List.of(),original.stream().map(TerrainFrame.Section::location).toList(),rotations));
        var removals=SceneTransaction.builder(2);terrain.synchronize(leave,null,removals);
        assertEquals(5,removals.build().removals().instanceIds().remaining());assertEquals(97,terrain.parkedCount());
        var wake=new TerrainFrame(3,true,rebuilt,new TerrainFrame.SceneDelta(owner,3,2,rebuilt,List.of(),view.complete()));
        var resumed=SceneTransaction.builder(3);terrain.synchronize(wake,null,resumed);
        var edits=resumed.build();assertEquals(97,terrain.exactSourceWakes());assertEquals(5,edits.upserts().instances().size());
        assertEquals(0,edits.upserts().meshes().size());assertEquals(102,terrain.attributes().size());assertEquals(0,terrain.parkedBytes());
    }

    @Test void oneUlpUvEditWithMatchingFingerprintMustReachTheAtlasMesh()throws Exception{
        try(var atlas=new top.ceroxe.mcvulkanrt.bridge.AtlasReader()){
            var rgba=new byte[]{-1,-1,-1,-1};top.ceroxe.mcvulkanrt.bridge.AtlasTestAccess.stage(atlas,40,1,rgba,rgba,null,null);
            var layer=net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT;
            var xyz=new float[]{0,0,0,1,0,0,1,1,0,0,1,0};
            var first=TerrainAttributePublicationTest.quad(layer,xyz,.25f,.5f).section(0,0,0,1);
            var next=TerrainAttributePublicationTest.quad(layer,xyz,Math.nextUp(.25f),.5f).section(0,0,0,1);
            assertEquals(first.mesh().shadowFingerprint,next.mesh().shadowFingerprint);
            terrain.synchronize(new TerrainFrame(1,true,List.of(first),new TerrainFrame.SceneDelta(owner,1,0,List.of(first),List.of())),atlas,SceneTransaction.builder(1));
            terrain.synchronize(new TerrainFrame(2,true,List.of(),new TerrainFrame.SceneDelta(owner,2,1,List.of(),List.of(first.location()),view.leave(0))),atlas,SceneTransaction.builder(2));
            var transaction=SceneTransaction.builder(3);
            terrain.synchronize(new TerrainFrame(3,true,List.of(next),new TerrainFrame.SceneDelta(owner,3,2,List.of(next),List.of(),view.complete())),atlas,transaction);
            assertEquals(0,terrain.exactSourceWakes());assertEquals(Math.nextUp(.25f)*2,transaction.build().upserts().meshes().getFirst().textureCoordinates().get(0));
        }
    }
    @Test void unloadedOrCompiledEmptyRetiresEvenWhenBothSnapshotsStayIdentical()throws Exception{
        for(boolean unload:List.of(false,true)){
            publish(0,Map.of());publish(null,view.leave(0));
            if(unload)view.unload();else view.complete();
            var removal=synchronize().removals();assertEquals(2,removal.instanceIds().remaining());
            assertEquals(2,removal.meshIds().remaining());assertEquals(3,removal.materialIds().remaining());
            assertEquals(1,removal.textureIds().remaining());assertEquals(0,terrain.parkedBytes());assertEquals(0,optics.parkedBytes());
            assertFalse(synchronize().hasChanges());
        }
    }
    @Test void deletionWithoutProofAndMissedOrForeignPublicationReleaseBothLeaves()throws Exception{
        publish(0,Map.of());assertEquals(2,publish(null,Map.of()).removals().instanceIds().remaining());
        for(boolean worldChange:List.of(false,true)){
            publish(0,Map.of());publish(null,view.leave(0));
            var old=frame;var source=worldChange?new Object():owner;
            frame=new TerrainFrame(revision+2,true,List.of(),new TerrainFrame.SceneDelta(source,revision+2,revision+1,List.of(),List.of()),
                    new TerrainFrame.OpticalSections(source,revision+2,revision+1,List.of(),List.of(),List.of()));
            assertEquals(2,synchronize().removals().instanceIds().remaining());
            assertEquals(0,terrain.parkedCount());assertFalse(optics.hasLeaves());
            assertNotSame(old.sceneDelta(),frame.sceneDelta());view.unload();
        }
    }
    @Test void bothBudgetLimitsAndTicketIdentityAreEnforced(){
        var first=view.leave(1).get(1L);var second=view.leave(2).get(2L);
        var leaves=new ParkedLeaves<String,Integer>(2,100);
        assertFalse(leaves.park("big",0,first,101));assertTrue(leaves.park("a",1,first,90));
        assertFalse(leaves.park("b",2,second,11));assertTrue(leaves.park("b",2,second,10));
        assertFalse(leaves.park("c",3,first,0));assertEquals(100,leaves.bytes());
        assertNull(leaves.wake("a",first));view.complete();assertNull(leaves.wake("a",second));
        assertEquals(1,leaves.wake("a",first));assertEquals(10,leaves.bytes());
        assertTrue(leaves.retire(false,(key,v)->assertEquals("b",key)));assertEquals(0,leaves.bytes());
    }
    @Test void compiledDestinationTakesOnlyItsOwnSlotsExclusiveMeshAndStartsFreshHistory()throws Exception{
        for(boolean edited:List.of(false,true)){
            var scene=new RetainedTerrainScene();var moves=new ViewAreaRotationFixture();
            var start=TerrainAttributePublicationTest.mesh(0).section(0,0,0,1);
            var end=TerrainAttributePublicationTest.mesh(edited?.25f:0).section(16,0,0,1);
            var add=SceneTransaction.builder(1);
            scene.synchronize(new TerrainFrame(1,true,List.of(start),new TerrainFrame.SceneDelta(owner,1,0,List.of(start),List.of())),null,add);
            var original=add.build().upserts().instances().getFirst();
            var leave=new TerrainFrame(2,true,List.of(),new TerrainFrame.SceneDelta(owner,2,1,List.of(),List.of(start.location()),
                    moves.leave(start.location().sectionKey(),end.location().sectionKey())));
            scene.synchronize(leave,null,SceneTransaction.builder(2));
            assertEquals(0,scene.attributes().getFirst().roles());assertNull(scene.lightRange());
            assertFalse(scene.synchronize(leave,null,SceneTransaction.builder(3)));
            var arrive=SceneTransaction.builder(4);
            scene.synchronize(new TerrainFrame(4,true,List.of(end),new TerrainFrame.SceneDelta(owner,3,2,List.of(end),List.of())),null,arrive);
            var edit=arrive.build();var newLeaf=edit.upserts().instances().getFirst();
            assertNotEquals(original.id(),newLeaf.id());assertEquals(original.id(),edit.removals().instanceIds().get(0));
            assertEquals(original.meshAssetId(),newLeaf.meshAssetId());assertFalse(edit.removals().meshIds().hasRemaining());
            assertEquals(edited?1:0,edit.upserts().meshes().size());assertEquals(0,scene.parkedBytes());
            assertEquals(newLeaf.id(),scene.attributes().getFirst().id());assertEquals(31|FULL_OPAQUE_COVERAGE,scene.attributes().getFirst().roles());
            var direct=new RetainedTerrainScene();
            direct.synchronize(new TerrainFrame(4,true,List.of(end)),null,SceneTransaction.builder(4));
            assertEquals(direct.lightRange(),scene.lightRange());
        }
    }
}
