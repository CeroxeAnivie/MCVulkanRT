package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.*;
import top.ceroxe.rt.renderer.api.*;
import static org.junit.jupiter.api.Assertions.*;

class FeatureSceneTest {
    private static final FeatureGeometry.Material MATERIAL=new FeatureGeometry.Material(null,true,false);
    private static FeatureVertices geometry(){return new FeatureVertices(new float[]{0,0,0,1,0,0,0,1,0},new float[0],new float[0],new float[0],new int[]{-1,-1,-1},new int[]{0,1,2});}
    private static FeatureGeometry.Part part(FeatureVertices vertices,Object key,float x){
        return new FeatureGeometry.Part(MATERIAL,vertices,2,new AffineTransform(new float[]{1,0,0,x,0,1,0,0,0,0,1,0}),key);
    }
    private static SceneTransaction update(FeatureScene scene,long revision,FeatureGeometry.Part...parts){
        assertTrue(scene.poll(new FeatureGeometry.Frame(0,0,0,List.of(parts),true)));
        var builder=SceneTransaction.builder(revision);scene.synchronize(builder);return builder.build();
    }
    private static FeatureScene immediateSlotRetirement(){
        return new FeatureScene(new ResidentFeatureGeometry.Limits(4096,64L<<20,300),0);
    }
    @Test void lightsAtSecondaryHitsSurviveBeyondTerrainAndLeaveWithThePose(){
        var scene=new FeatureScene();
        var range=new top.ceroxe.mcvulkanrt.lighting.BlockLightIndex.SectionRange(-1,-1,-1,1,1,1);
        var reflected=new FeatureGeometry.Part(MATERIAL,geometry(),2,
                new AffineTransform(0,-8,0,-80,1,0,0,100,0,0,-1,0),new Object());
        update(scene,1,reflected);scene.submitted(scene.primitives());
        assertTrue(scene.lightRange(range).containsPosition(-103,100,0));
        assertTrue(scene.lightRange(range).containsPosition(-80,116,0));
        assertNull(scene.lightRange(null));
        update(scene,2);
        assertEquals(range,scene.lightRange(range));
        scene.close();
    }
    @Test void temporaryOmissionOnlyChangesTheRayMaskAndClearsAcceptedMotionHistory(){
        var scene=new FeatureScene();var mesh=geometry();Object a=new Object(),b=new Object();
        update(scene,1,part(mesh,a,1),part(mesh,b,2));var first=scene.primitives();scene.submitted(first);
        assertFalse(update(scene,2,part(mesh,b,2)).hasChanges());
        var hidden=scene.primitives();assertEquals(2,hidden.size());
        var parked=hidden.primitives().getFirst();
        assertEquals(0,parked.visibilityMask());assertFalse(parked.castsShadow());
        assertEquals(first.primitives().getFirst().meshAssetId(),parked.meshAssetId());
        assertSame(first.primitives().getLast(),hidden.primitives().getLast());
        scene.submitted(hidden);
        assertFalse(update(scene,3,part(mesh,a,3),part(mesh,b,2)).hasChanges());
        var restored=scene.primitives().primitives().getFirst();
        assertEquals(14,restored.visibilityMask());assertTrue(restored.castsShadow());
        assertEquals(restored.transform(),restored.previousTransform());
        assertSame(first.primitives().getLast(),scene.primitives().primitives().getLast());
        scene.close();
    }
    @Test void parkedSlotsExpireInBoundedOrderWithoutDeletingLiveCasters(){
        var scene=new FeatureScene(new ResidentFeatureGeometry.Limits(4,4096,300),1);
        var mesh=geometry();Object a=new Object(),b=new Object(),c=new Object();
        update(scene,1,part(mesh,a,1),part(mesh,b,2),part(mesh,c,3));scene.submitted(scene.primitives());
        assertFalse(update(scene,2,part(mesh,c,3)).hasChanges());
        var parked=scene.primitives();assertEquals(2,parked.size());
        assertEquals(List.of(14,0),parked.primitives().stream().map(PrimitiveInstance::visibilityMask).toList());
        assertEquals(2f,parked.primitives().getLast().transform().element(3));
        for(int frame=3;frame<=13;frame++)update(scene,frame,part(mesh,c,3));
        assertEquals(1,scene.primitives().size());assertEquals(3f,scene.primitives().primitives().getFirst().transform().element(3));
        scene.close();
    }
    @Test void assetReloadKeepsExactCurrentSelectionsAndWorldPoses(){
        var scene=new FeatureScene();var mesh=geometry();Object key=new Object();
        var rigid=part(mesh,key,123);
        var fallback=new FeatureGeometry.Part(MATERIAL,geometry(),2);
        assertTrue(scene.poll(new FeatureGeometry.Frame(16,-32,48,List.of(rigid,fallback),true)));
        scene.resetAssets();
        var transaction=SceneTransaction.builder(1);
        assertTrue(scene.synchronize(transaction));
        assertEquals(2,scene.primitives().size());
        var poses=scene.primitives().primitives();
        assertEquals(123,poses.get(0).transform().element(3));
        assertEquals(16,poses.get(1).transform().element(3));
        assertEquals(-32,poses.get(1).transform().element(7));
        assertEquals(48,poses.get(1).transform().element(11));
        scene.reset();
        assertFalse(scene.synchronize(SceneTransaction.builder(2)));
        assertTrue(scene.primitives().isEmpty());
        scene.close();
    }
    @Test void sharedMeshChangesOnlyTheActualPoseAndOrderDoesNotCauseUploads(){
        var scene=immediateSlotRetirement();var vertices=geometry();Object a=new Object(),b=new Object();
        var first=update(scene,1,part(vertices,a,0),part(vertices,b,3));
        assertEquals(1,first.upserts().meshes().size());assertTrue(first.upserts().instances().isEmpty());
        assertEquals(2,scene.primitives().size());
        assertEquals(scene.primitives().primitives().getFirst().meshAssetId(),scene.primitives().primitives().getLast().meshAssetId());
        var moved=update(scene,2,part(vertices,a,0),part(vertices,b,4));
        assertFalse(moved.hasChanges());assertEquals(4f,scene.primitives().primitives().getLast().transform().element(3));
        var batch=scene.primitives();
        var reordered=update(scene,3,part(vertices,b,4),part(vertices,a,0));assertFalse(reordered.hasChanges());
        assertSame(batch,scene.primitives());
        var removed=update(scene,4);assertEquals(0,removed.removals().instanceIds().remaining());assertTrue(scene.primitives().isEmpty());
        assertFalse(removed.hasChanges());assertEquals(1,scene.residentMeshCount());
        assertFalse(update(scene,5).hasChanges());scene.close();
    }
    @Test void fallbackUsesExactGeometryContentInsteadOfArrayIdentity(){
        var scene=new FeatureScene();
        assertEquals(1,update(scene,1,part(geometry(),null,0)).upserts().meshes().size());
        assertFalse(update(scene,2,part(geometry(),null,0)).hasChanges());scene.close();
    }
    @Test void removingAnEarlyCasterDoesNotRebindTheUnchangedSuffix(){
        var scene=immediateSlotRetirement();var mesh=geometry();
        var all=new FeatureGeometry.Part[1024];
        for(int i=0;i<all.length;i++)all[i]=part(mesh,new Object(),i);
        update(scene,1,all);var first=scene.primitives();scene.submitted(first);

        var remaining=java.util.Arrays.copyOfRange(all,1,all.length);
        assertFalse(update(scene,2,remaining).hasChanges());
        var second=scene.primitives();
        assertEquals(1023,second.size());
        assertSame(first.primitives().getLast(),second.primitives().getFirst());
        for(int i=1;i<second.size();i++)assertSame(first.primitives().get(i),second.primitives().get(i));

        var moved=remaining[remaining.length-1];
        remaining[remaining.length-1]=part(mesh,moved.identity(),2000);
        scene.submitted(second);
        assertFalse(update(scene,3,remaining).hasChanges());
        var primitive=scene.primitives().primitives().getFirst();
        assertEquals(2000f,primitive.transform().element(3));
        assertEquals(1023f,primitive.previousTransform().element(3));
        scene.close();
    }
    @Test void multipleHolesAndNewCastersRemainDenseWithoutDroppingLiveParts(){
        var scene=immediateSlotRetirement();var mesh=geometry();
        var a=part(mesh,new Object(),1);var b=part(mesh,new Object(),2);
        var c=part(mesh,new Object(),3);var d=part(mesh,new Object(),4);
        var e=part(mesh,new Object(),5);var f=part(mesh,new Object(),6);
        var g=part(mesh,new Object(),7);
        update(scene,1,a,b,c,d,e,f);var first=scene.primitives();scene.submitted(first);
        assertFalse(update(scene,2,e,c,g).hasChanges());
        var next=scene.primitives();
        assertEquals(List.of(7f,5f,3f),next.primitives().stream().map(p->p.transform().element(3)).toList());
        assertSame(first.primitives().get(2),next.primitives().get(2));
        assertFalse(update(scene,3,c,g,e).hasChanges());assertSame(next,scene.primitives());
        assertFalse(update(scene,4).hasChanges());
        assertTrue(scene.primitives().isEmpty());scene.close();
    }
    @Test void incompleteCaptureDoesNotRepublishStaleCastersAndNextFrameRecovers(){
        var scene=new FeatureScene();var caster=part(geometry(),new Object(),0);
        update(scene,1,caster);
        assertFalse(scene.poll(new FeatureGeometry.Frame(0,0,0,List.of(caster),false)));
        var removal=SceneTransaction.builder(2);
        assertFalse(scene.synchronize(removal));
        assertFalse(removal.build().hasChanges());
        assertEquals(0,scene.primitives().primitives().getFirst().visibilityMask());
        assertFalse(update(scene,3,caster).hasChanges());
        assertEquals(1,scene.primitives().size());
        scene.close();
    }
    private static FeatureVertices deformed(){
        var old=geometry();var positions=old.positions().clone();positions[0]=.125f;
        return new FeatureVertices(positions,old.uv(),old.light(),old.normals(),old.colors(),old.indices());
    }
    @Test void exclusiveDeformationRetainsMeshAndInstanceIdentities(){
        var scene=new FeatureScene();Object key=new Object();
        var first=update(scene,1,part(geometry(),key,2));long mesh=first.upserts().meshes().getFirst().id();
        var changed=update(scene,2,part(deformed(),key,2));
        assertEquals(1,changed.upserts().meshes().size());assertEquals(mesh,changed.upserts().meshes().getFirst().id());
        assertEquals(.125f,changed.upserts().meshes().getFirst().positions().get(0));
        assertTrue(changed.upserts().instances().isEmpty());assertFalse(changed.removals().hasChanges());
        assertFalse(update(scene,3,part(deformed(),key,2)).hasChanges());
        assertFalse(update(scene,4).hasChanges());
        assertEquals(1,scene.residentMeshCount());scene.close();
    }
    @Test void deformedVerticesUseCurrentPoseButTintChangesPreserveRigidHistory(){
        var scene=new FeatureScene();Object key=new Object();var original=geometry();
        update(scene,1,part(original,key,2));scene.submitted(scene.primitives());
        var tinted=new FeatureVertices(original.positions(),original.uv(),original.light(),original.normals(),
                new int[]{0x7fffffff,-1,-1},original.indices());
        var tint=update(scene,2,part(tinted,key,4));
        assertEquals(0x7fffffff,tint.upserts().meshes().getFirst().vertexColorsRgba8().get(0));
        var rigid=scene.primitives().primitives().getFirst();
        assertEquals(2f,rigid.previousTransform().element(3));
        scene.submitted(scene.primitives());
        var changed=update(scene,3,part(deformed(),key,6));
        assertEquals(.125f,changed.upserts().meshes().getFirst().positions().get(0));
        assertEquals(6f,scene.primitives().primitives().getFirst().previousTransform().element(3));
        assertEquals(14,scene.primitives().primitives().getFirst().visibilityMask(),"Shadow, bounce and secondary; do not steal the primary receiver role");
        scene.close();
    }
    @Test void deferredAlphaIsNotReplacedByStaleReadAndPublicationInvalidatesWhenReady(){
        Object texture=new Object(),gpu=new Object();
        var old=new FeatureScene.Image(texture,gpu,1);
        var waiting=FeatureScene.ImageSample.capture(old,2);
        assertFalse(waiting.ready());
        old.ready=true;
        assertTrue(waiting.current(old,texture,gpu,2),"A stale read finishing does not make it current");
        assertFalse(FeatureScene.ImageSample.capture(old,2).ready());
        var next=new FeatureScene.Image(texture,gpu,2);
        var omitted=FeatureScene.ImageSample.capture(next,2);
        assertFalse(waiting.current(next,texture,gpu,2));
        assertTrue(omitted.current(next,texture,gpu,2));
        assertFalse(omitted.current(next,texture,gpu,3));
        next.ready=true;
        assertFalse(omitted.current(next,texture,gpu,2),"Same image identity cannot hide the fence transition");
        assertTrue(FeatureScene.ImageSample.capture(next,2).ready());
    }
    @Test void changedSharedGeometrySplitsWithoutOverwritingItsOtherUser(){
        var scene=new FeatureScene();Object a=new Object(),b=new Object();var shared=geometry();
        var first=update(scene,1,part(shared,a,0),part(shared,b,3));long original=first.upserts().meshes().getFirst().id();
        var changed=update(scene,2,part(deformed(),a,0),part(shared,b,3));
        assertEquals(1,changed.upserts().meshes().size());assertNotEquals(original,changed.upserts().meshes().getFirst().id());
        assertTrue(changed.upserts().instances().isEmpty());assertFalse(changed.removals().hasChanges());
        assertNotEquals(original,scene.primitives().primitives().getFirst().meshAssetId());
        assertEquals(original,scene.primitives().primitives().getLast().meshAssetId());
        assertFalse(update(scene,3,part(deformed(),a,0),part(shared,b,3)).hasChanges());scene.close();
    }
    @Test void laterNewUserOfOldContentDoesNotAliasAnInPlaceDeformation(){
        var scene=new FeatureScene();Object a=new Object(),b=new Object();var old=geometry();
        var first=update(scene,1,part(old,a,0));long original=first.upserts().meshes().getFirst().id();
        var changed=update(scene,2,part(deformed(),a,0),part(old,b,3));
        assertEquals(2,changed.upserts().meshes().size());
        assertEquals(2,changed.upserts().meshes().stream().map(MeshAsset::id).distinct().count());
        assertEquals(original,changed.upserts().meshes().getFirst().id());
        assertEquals(original,scene.primitives().primitives().getFirst().meshAssetId());
        assertNotEquals(original,scene.primitives().primitives().getLast().meshAssetId());
        assertFalse(changed.removals().hasChanges());scene.close();
    }
    @Test void earlierNewUserPreventsOverwritingTheSharedPreviousMesh(){
        var scene=new FeatureScene();Object a=new Object(),b=new Object();var old=geometry();
        var first=update(scene,1,part(old,a,0));long original=first.upserts().meshes().getFirst().id();
        var changed=update(scene,2,part(old,b,3),part(deformed(),a,0));
        assertEquals(1,changed.upserts().meshes().size());assertNotEquals(original,changed.upserts().meshes().getFirst().id());
        assertTrue(changed.upserts().instances().isEmpty());assertEquals(2,scene.primitives().size());
        assertFalse(changed.removals().hasChanges());scene.close();
    }
    @Test void removingTheOtherUserAllowsTheRemainingOwnerToRetainItsMesh(){
        var scene=immediateSlotRetirement();Object a=new Object(),b=new Object();var shared=geometry();
        var first=update(scene,1,part(shared,a,0),part(shared,b,3));long original=first.upserts().meshes().getFirst().id();
        var removed=update(scene,2,part(shared,a,0));
        assertFalse(removed.hasChanges());assertEquals(1,scene.primitives().size());
        var changed=update(scene,3,part(deformed(),a,0));
        assertEquals(original,changed.upserts().meshes().getFirst().id());
        assertTrue(changed.upserts().instances().isEmpty());assertFalse(changed.removals().hasChanges());scene.close();
    }
    @Test void materialChangesKeepTheInstanceButDoNotOverwriteTheOldMaterialMesh(){
        var scene=new FeatureScene();Object key=new Object();var vertices=geometry();
        var first=update(scene,1,part(vertices,key,0));long mesh=first.upserts().meshes().getFirst().id();
        assertEquals(mesh,scene.primitives().primitives().getFirst().meshAssetId());
        var material=new FeatureGeometry.Material(null,false,false);
        var changed=update(scene,2,new FeatureGeometry.Part(material,vertices,2,AffineTransform.identity(),key));
        assertEquals(1,changed.upserts().meshes().size());assertNotEquals(mesh,changed.upserts().meshes().getFirst().id());
        assertTrue(changed.upserts().instances().isEmpty());
        assertEquals(changed.upserts().meshes().getFirst().id(),scene.primitives().primitives().getFirst().meshAssetId());
        assertEquals(mesh,changed.removals().meshIds().get(0));assertEquals(1,changed.removals().materialIds().remaining());
        scene.close();
    }
    @Test void materialSwitchCanReleaseAndReacquireTheSameMeshInOneFrame(){
        var scene=new FeatureScene();
        var mesh=geometry();Object first=new Object(),second=new Object();
        long firstMesh=update(scene,1,part(mesh,first,0)).upserts().meshes().getFirst().id();
        var otherMaterial=new FeatureGeometry.Material(null,false,false);
        var otherPart=new FeatureGeometry.Part(otherMaterial,mesh,2,AffineTransform.identity(),first);
        var transfer=update(scene,2,otherPart,part(mesh,second,3));
        assertEquals(1,transfer.upserts().meshes().size());
        assertFalse(transfer.removals().hasChanges());
        assertEquals(firstMesh,scene.primitives().primitives().getLast().meshAssetId());
        var removed=update(scene,3,otherPart);
        assertFalse(removed.hasChanges());
        assertEquals(2,scene.residentMeshCount());
        assertFalse(update(scene,4,otherPart).hasChanges());scene.close();
    }
    @Test void oneUlpPoseChangesTheExactBatchWithoutMutatingPersistentScene(){
        var scene=new FeatureScene();Object key=new Object();var vertices=geometry();
        update(scene,1,part(vertices,key,1));var first=scene.primitives();scene.submitted(first);
        float moved=Math.nextUp(1f);
        assertFalse(update(scene,2,part(vertices,key,moved)).hasChanges());
        var batch=scene.primitives();assertNotSame(first,batch);
        var primitive=batch.primitives().getFirst();
        assertEquals(moved,primitive.transform().element(3));assertEquals(1f,primitive.previousTransform().element(3));
        assertEquals(14,primitive.visibilityMask());assertTrue(primitive.castsShadow());
        scene.submitted(batch);assertFalse(update(scene,3,part(vertices,key,moved)).hasChanges());
        var settled=scene.primitives();assertEquals(moved,settled.primitives().getFirst().previousTransform().element(3));
        assertFalse(update(scene,4,part(vertices,key,moved)).hasChanges());assertSame(settled,scene.primitives());scene.close();
    }
    @Test void oneUlpVertexAndNormalChangesRemainRealMeshUpdates(){
        var scene=new FeatureScene();Object key=new Object();var base=geometry();
        float[] normals={.2f,.3f,.9f,.2f,.3f,.9f,.2f,.3f,.9f};
        var initial=new FeatureVertices(base.positions(),base.uv(),base.light(),normals,base.colors(),base.indices());
        var first=update(scene,1,part(initial,key,0));long id=first.upserts().meshes().getFirst().id();
        var positions=initial.positions().clone();positions[0]=Math.nextUp(positions[0]);
        var moved=new FeatureVertices(positions,base.uv(),base.light(),normals,base.colors(),base.indices());
        var changed=update(scene,2,part(moved,key,0));
        assertEquals(id,changed.upserts().meshes().getFirst().id());
        assertEquals(positions[0],changed.upserts().meshes().getFirst().positions().get(0));
        normals=normals.clone();normals[0]=Math.nextUp(normals[0]);
        changed=update(scene,3,part(new FeatureVertices(positions,base.uv(),base.light(),normals,base.colors(),base.indices()),key,0));
        assertEquals(id,changed.upserts().meshes().getFirst().id());
        assertEquals(normals[0],changed.upserts().meshes().getFirst().normals().get(0));
        assertTrue(changed.upserts().instances().isEmpty());scene.close();
    }
    @Test void rejectedFramesDoNotAdvancePreviousSuccessfulPose(){
        var scene=new FeatureScene();Object key=new Object();var vertices=geometry();
        update(scene,1,part(vertices,key,0));scene.submitted(scene.primitives());
        update(scene,2,part(vertices,key,1));var rejected=scene.primitives();
        update(scene,3,part(vertices,key,2));var accepted=scene.primitives();
        assertEquals(0f,accepted.primitives().getFirst().previousTransform().element(3));
        assertThrows(IllegalStateException.class,()->scene.submitted(rejected));
        scene.submitted(accepted);update(scene,4,part(vertices,key,3));
        assertEquals(2f,scene.primitives().primitives().getFirst().previousTransform().element(3));scene.close();
    }
    @Test void successfullyOmittedPrimitivesDisappearAndReappearWithoutBorrowedMotion(){
        var scene=new FeatureScene();Object key=new Object();var vertices=geometry();
        update(scene,1,part(vertices,key,1));scene.submitted(scene.primitives());
        update(scene,2);scene.submitted(scene.primitives());
        update(scene,3,part(vertices,key,5));
        var primitive=scene.primitives().primitives().getFirst();
        assertEquals(5f,primitive.transform().element(3));assertEquals(5f,primitive.previousTransform().element(3));
        scene.reset();assertTrue(scene.primitives().isEmpty());scene.close();
    }
    @Test void rejectedOmissionRetainsTheAcceptedPoseAcrossDenseSlotRelocation(){
        var scene=immediateSlotRetirement();var vertices=geometry();Object first=new Object(),second=new Object();
        update(scene,1,part(vertices,first,1),part(vertices,second,10));scene.submitted(scene.primitives());
        update(scene,2,part(vertices,second,11));
        update(scene,3,part(vertices,first,3),part(vertices,second,12));
        var rows=scene.primitives().primitives();
        assertEquals(12f,rows.getFirst().transform().element(3));
        assertEquals(10f,rows.getFirst().previousTransform().element(3));
        assertEquals(3f,rows.getLast().transform().element(3));
        assertEquals(1f,rows.getLast().previousTransform().element(3));
        scene.close();
    }
    @Test void affineBoundsContainEveryTransformedCornerWithShearAndNegativeScale(){
        double[] box={-2,-3,-4,5,6,7};var transform=new AffineTransform(new float[]{-2,.5f,1,11,1,3,-.5f,-7,0,2,-1,4});
        double[] actual=FeatureBounds.transform(box,transform);double[] expected={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
        for(double x:new double[]{-2,5})for(double y:new double[]{-3,6})for(double z:new double[]{-4,7})for(int a=0;a<3;a++){
            double p=transform.element(a*4)*x+transform.element(a*4+1)*y+transform.element(a*4+2)*z+transform.element(a*4+3);expected[a]=Math.min(expected[a],p);expected[a+3]=Math.max(expected[a+3],p);
        }assertArrayEquals(expected,actual,0);
    }
    @Test void affineBoundsCanReuseOutputStorage(){
        double[] box={-2,-3,-4,5,6,7},out=new double[6];
        var transform=new AffineTransform(new float[]{-2,.5f,1,11,1,3,-.5f,-7,0,2,-1,4});
        FeatureBounds.transform(box,transform,out);
        double[] expected=FeatureBounds.transform(box,transform);
        assertArrayEquals(expected,out,0);
        var moved=new AffineTransform(new float[]{1,0,0,3,0,1,0,4,0,0,1,5});
        FeatureBounds.transform(box,moved,out);
        assertArrayEquals(new double[]{1,1,1,8,10,12},out,0);
    }
}
