package top.ceroxe.mcvulkanrt.renderer;

import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

class FrameSceneTest {
    private static SceneInstance instance(long id,long mesh,int key,float x){
        return SceneInstance.builder(id,mesh).visibilityMask(3)
                .transform(new AffineTransform(new float[]{1,0,0,x,0,1,0,0,0,0,1,0}))
                .renderState(InstanceRenderState.builder().objectMask(key).build()).build();
    }
    @Test void reorderKeepsTheExactBatchAndSharedAssetsKeepIndependentInstances(){
        var scene=new FrameScene();var a=instance(2,10,7,0);var b=instance(1,10,8,16);
        scene.begin();scene.select(a,true);scene.select(b,true);var first=scene.finish(FramePrimitiveBatch.empty());
        assertEquals(2,first.size());assertEquals(8,first.primitives().getFirst().renderState().objectMask());
        scene.begin();scene.select(b,true);scene.select(a,true);assertSame(first,scene.finish(FramePrimitiveBatch.empty()));
    }
    @Test void receiverMembershipChangesTheHardwareMaskWithoutChangingMeshOrFadeIdentity(){
        var scene=new FrameScene();var source=instance(1,10,7,0);
        scene.begin();scene.select(source,true);var visible=scene.finish(FramePrimitiveBatch.empty()).primitives().getFirst();
        assertEquals(3,visible.visibilityMask());
        scene.begin();scene.select(source,false);var hidden=scene.finish(FramePrimitiveBatch.empty()).primitives().getFirst();
        assertEquals(2,hidden.visibilityMask());assertEquals(visible.meshAssetId(),hidden.meshAssetId());
        assertEquals(visible.renderState(),hidden.renderState());assertEquals(visible.transform(),hidden.transform());
    }
    @Test void absentCachedAssetsNeverRemainInTheCurrentFrame(){
        var scene=new FrameScene();scene.begin();scene.select(instance(1,10,7,0),true);scene.finish(FramePrimitiveBatch.empty());
        scene.begin();assertTrue(scene.finish(FramePrimitiveBatch.empty()).isEmpty());
        scene.reset();scene.begin();assertTrue(scene.finish(FramePrimitiveBatch.empty()).isEmpty());
    }
    @Test void exactTerrainChangesAndFeaturePosesInvalidateTheBatch(){
        var scene=new FrameScene();var source=instance(1,10,7,1);
        scene.begin();scene.select(source,true);var first=scene.finish(FramePrimitiveBatch.empty());
        scene.begin();scene.select(instance(1,10,7,Math.nextUp(1f)),true);var moved=scene.finish(FramePrimitiveBatch.empty());
        assertNotEquals(first,moved);
        var feature=FramePrimitiveBatch.builder().add(PrimitiveInstance.builder(20).visibilityMask(2).build()).build();
        scene.begin();scene.select(source,true);var combined=scene.finish(feature);assertEquals(2,combined.size());
        assertSame(feature.primitives().getFirst(),combined.primitives().getLast());
    }
}
