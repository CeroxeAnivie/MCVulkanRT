package top.ceroxe.mcvulkanrt.renderer;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

class FeatureSceneIdentityTest {
    private static final FeatureGeometry.Material MATERIAL=new FeatureGeometry.Material(null,true,false);
    private static FeatureVertices vertices(float x) {
        return new FeatureVertices(new float[]{x,0,0,x+1,0,0,x,1,0},new float[]{0,0,1,0,0,1},
                new float[]{0,0,0,0,0,0},new float[]{0,0,1,0,0,1,0,0,1},new int[]{-1,-1,-1},new int[]{0,1,2});
    }
    private static FeatureGeometry.Part part(Object key,FeatureVertices vertices,float x) {
        return new FeatureGeometry.Part(MATERIAL,vertices,3,
                new AffineTransform(new float[]{1,0,0,x,0,1,0,0,0,0,1,0}),key);
    }
    private static SceneTransaction sync(FeatureScene scene,long revision,int origin,FeatureGeometry.Part... parts) {
        var builder=SceneTransaction.builder(revision);
        scene.synchronize(new FeatureGeometry.Frame(origin,0,0,List.of(parts),true),builder,new AtlasReader(),new ArrayList<>());
        return builder.build();
    }
    @Test void reorderRetainsBothMeshAndInstanceIdsWithoutUploads() {
        var scene=new FeatureScene();Object ka=new Object(),kb=new Object();
        var a=part(ka,vertices(.25f),3);var b=part(kb,vertices(2),5);
        var initial=sync(scene,1,0,a,b);assertEquals(2,initial.upserts().meshes().size());
        var reordered=sync(scene,2,0,b,a);
        assertTrue(reordered.upserts().meshes().isEmpty());assertTrue(reordered.upserts().instances().isEmpty());
        assertEquals(0,reordered.removals().meshIds().remaining());assertEquals(2,scene.count());
    }
    @Test void insertionAndNonTailRemovalTouchOnlyThatSource() {
        var scene=new FeatureScene();
        var a=part(new Object(),vertices(0),0);var b=part(new Object(),vertices(2),0);var c=part(new Object(),vertices(4),0);
        var initial=sync(scene,1,0,a,b);long bId=initial.upserts().meshes().get(1).id();
        var inserted=sync(scene,2,0,c,a,b);assertEquals(1,inserted.upserts().meshes().size());
        var removed=sync(scene,3,0,c,a);assertTrue(removed.upserts().meshes().isEmpty());
        assertEquals(1,removed.removals().meshIds().remaining());assertEquals(bId,removed.removals().meshIds().get(0));
        assertEquals(1,removed.removals().instanceIds().remaining());assertEquals(bId,removed.removals().instanceIds().get(0));
    }
    @Test void poseChangesUseOnlyInstanceAndOriginRebaseDoesNotChangeWorldPose() {
        var scene=new FeatureScene();Object key=new Object();var mesh=vertices(.25f);
        var initial=sync(scene,1,0,part(key,mesh,5));long id=initial.upserts().meshes().getFirst().id();
        var rebased=sync(scene,2,16,part(key,mesh,-11));
        assertTrue(rebased.upserts().meshes().isEmpty());assertTrue(rebased.upserts().instances().isEmpty());
        var moved=sync(scene,3,16,part(key,mesh,-10));
        assertTrue(moved.upserts().meshes().isEmpty());assertEquals(1,moved.upserts().instances().size());
        assertEquals(id,moved.upserts().instances().getFirst().id());
    }
    @Test void evenOneFloatStepOfRealGeometryIsStillPublished() {
        var scene=new FeatureScene();Object key=new Object();
        var initial=sync(scene,1,0,part(key,vertices(.25f),0));
        var changed=sync(scene,2,0,part(key,vertices(Math.nextUp(.25f)),0));
        assertEquals(1,changed.upserts().meshes().size());
        assertEquals(initial.upserts().meshes().getFirst().id(),changed.upserts().meshes().getFirst().id());
    }
    @Test void fallbackSlotsAreNotShiftedByKeyedPartsAndStillPublishTheirChanges() {
        var scene=new FeatureScene();var fallback=part(null,vertices(0),0);
        var a=part(new Object(),vertices(2),0);var b=part(new Object(),vertices(4),0);
        var initial=sync(scene,1,0,fallback,a);long fallbackId=initial.upserts().meshes().getFirst().id();
        var inserted=sync(scene,2,0,b,fallback,a);assertEquals(1,inserted.upserts().meshes().size());
        assertNotEquals(fallbackId,inserted.upserts().meshes().getFirst().id());
        var changed=sync(scene,3,0,b,part(null,vertices(.125f),0),a);
        assertEquals(1,changed.upserts().meshes().size());assertEquals(fallbackId,changed.upserts().meshes().getFirst().id());
        var empty=sync(scene,4,0);assertEquals(3,empty.removals().meshIds().remaining());assertEquals(0,scene.count());
    }
}
