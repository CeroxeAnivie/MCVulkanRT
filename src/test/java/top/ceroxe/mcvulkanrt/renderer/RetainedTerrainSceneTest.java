package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

class RetainedTerrainSceneTest {
    @Test void equivalentRecompilesAndCameraOrderKeepGeometryAndInstanceIdentities()throws Exception{
        var scene=new RetainedTerrainScene();var a=TerrainAttributePublicationTest.mesh(0);
        var first=SceneTransaction.builder(1);
        scene.synchronize(new TerrainFrame(1,true,List.of(a.section(0,0,0,1),a.section(16,0,0,1))),null,first);
        var initial=first.build();assertEquals(1,initial.upserts().meshes().size());assertEquals(2,initial.upserts().instances().size());
        var one=initial.upserts().instances().get(0);var two=initial.upserts().instances().get(1);
        assertEquals(one.meshAssetId(),two.meshAssetId());assertNotEquals(one.id(),two.id());
        var b=TerrainAttributePublicationTest.mesh(0);var reordered=SceneTransaction.builder(2);
        assertFalse(scene.synchronize(new TerrainFrame(2,true,List.of(b.section(16,0,0,1),b.section(0,0,0,1))),null,reordered));
        assertFalse(reordered.build().hasChanges());assertTrue(scene.attributes().isEmpty());
        var split=SceneTransaction.builder(3);var moved=TerrainAttributePublicationTest.mesh(.125f);
        scene.synchronize(new TerrainFrame(3,true,List.of(b.section(16,0,0,1),moved.section(0,0,0,1))),null,split);
        var edit=split.build();assertEquals(1,edit.upserts().meshes().size());assertEquals(1,edit.upserts().instances().size());
        assertEquals(one.id(),edit.upserts().instances().getFirst().id());
        assertNotEquals(two.meshAssetId(),edit.upserts().instances().getFirst().meshAssetId());
        assertFalse(edit.removals().hasChanges(),"One owner's edit must preserve the other owner's shared BLAS");
        var retired=SceneTransaction.builder(4);scene.synchronize(new TerrainFrame(4,true,List.of()),null,retired);
        var removal=retired.build();assertEquals(2,removal.removals().instanceIds().remaining());
        assertEquals(2,removal.removals().meshIds().remaining());assertEquals(0,scene.size());assertNull(scene.lightRange());
    }
    @Test void atlasResetRebuildsGeometryAndAttributesWithoutStaleRemovals()throws Exception{
        var scene=new RetainedTerrainScene();var mesh=TerrainAttributePublicationTest.mesh(0);
        var frame=new TerrainFrame(1,true,List.of(mesh.section(-16,32,48,1)));
        scene.synchronize(frame,null,SceneTransaction.builder(1));
        assertEquals(-3,scene.lightRange().minX());assertEquals(0,scene.lightRange().minY());
        scene.reset();var reset=SceneTransaction.builder(2).resetScene();scene.synchronize(frame,null,reset);
        var update=reset.build();assertEquals(1,update.upserts().meshes().size());assertEquals(1,scene.attributes().size());
        assertFalse(update.removals().hasChanges());
    }
    @Test void missedPublicationFallsBackToSnapshotAndLaterDeltasStayExact()throws Exception{
        var scene=new RetainedTerrainScene();var mesh=TerrainAttributePublicationTest.mesh(0);var owner=new Object();
        var a=mesh.section(0,0,0,1);var b=mesh.section(16,0,0,1);
        var first=new TerrainFrame(1,true,List.of(a),new TerrainFrame.SceneDelta(owner,1,0,List.of(a),List.of()));
        scene.synchronize(first,null,SceneTransaction.builder(1));
        var faded=mesh.section(0,0,0,.4f);var edit=SceneTransaction.builder(2);
        assertFalse(scene.synchronize(new TerrainFrame(2,true,List.of(faded),new TerrainFrame.SceneDelta(owner,2,1,List.of(faded),List.of())),null,edit));
        assertFalse(edit.build().hasChanges());assertEquals(.4f,scene.attributes().getFirst().visibility());
        // Publication 3 was never consumed. Its addition must come from the full snapshot of 4.
        var skipped=SceneTransaction.builder(3);
        scene.synchronize(new TerrainFrame(4,true,List.of(a,b),new TerrainFrame.SceneDelta(owner,4,3,List.of(a),List.of())),null,skipped);
        assertEquals(2,scene.size());assertEquals(1,skipped.build().upserts().instances().size());
        var remove=SceneTransaction.builder(4);
        scene.synchronize(new TerrainFrame(5,true,List.of(b),new TerrainFrame.SceneDelta(owner,5,4,List.of(),List.of(a.location()))),null,remove);
        var removed=remove.build();assertEquals(1,removed.removals().instanceIds().remaining());
        assertFalse(removed.removals().meshIds().hasRemaining(),"Remaining shared owner keeps its mesh");
        assertEquals(1,scene.size());assertEquals(2,scene.lightRange().maxX());
    }
}
