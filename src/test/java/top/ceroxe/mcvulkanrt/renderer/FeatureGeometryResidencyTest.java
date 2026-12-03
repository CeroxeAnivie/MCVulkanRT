package top.ceroxe.mcvulkanrt.renderer;

import java.util.List;
import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.FeatureGeometry;
import top.ceroxe.mcvulkanrt.bridge.FeatureVertices;
import top.ceroxe.rt.renderer.api.AffineTransform;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import static org.junit.jupiter.api.Assertions.*;

class FeatureGeometryResidencyTest {
    private static final FeatureGeometry.Material MATERIAL=new FeatureGeometry.Material(null,true,false);
    private static FeatureVertices geometry(float x){
        return new FeatureVertices(new float[]{x,0,0,1,0,0,0,1,0},new float[0],new float[0],new float[0],
                new int[]{-1,-1,-1},new int[]{0,1,2});
    }
    private static FeatureGeometry.Part part(FeatureVertices vertices,Object owner,float x){
        return new FeatureGeometry.Part(MATERIAL,vertices,2,new AffineTransform(1,0,0,x,0,1,0,0,0,0,1,0),owner);
    }
    private static FeatureScene scene(int meshes,long bytes,int idleFrames){
        return new FeatureScene(new ResidentFeatureGeometry.Limits(meshes,bytes,idleFrames),0);
    }
    private static SceneTransaction update(FeatureScene scene,long revision,FeatureGeometry.Part... parts){
        assertTrue(scene.poll(new FeatureGeometry.Frame(0,0,0,List.of(parts),true)));
        var transaction=SceneTransaction.builder(revision);scene.synchronize(transaction);return transaction.build();
    }
    @Test void acceptedOmissionExcludesCasterButReentryReusesItsResidentMesh(){
        var scene=scene(4,4096,20);Object owner=new Object();var vertices=geometry(0);
        long id=update(scene,1,part(vertices,owner,1)).upserts().meshes().getFirst().id();
        scene.submitted(scene.primitives());
        assertFalse(update(scene,2).hasChanges());
        assertTrue(scene.primitives().isEmpty());assertEquals(1,scene.residentMeshCount());
        scene.submitted(scene.primitives());
        assertFalse(update(scene,3,part(vertices,owner,5)).hasChanges());
        var primitive=scene.primitives().primitives().getFirst();
        assertEquals(id,primitive.meshAssetId());assertEquals(5f,primitive.previousTransform().element(3));
        assertEquals(5f,primitive.transform().element(3));assertEquals(2,primitive.visibilityMask());scene.close();
    }

    @Test void sealedRoomParksAndRestoresActualInstanceWithoutReuploadingGeometry() throws Exception {
        var scene = new FeatureScene(new ResidentFeatureGeometry.Limits(4,4096,20), 8);
        var pose = new AffineTransform(1,0,0,7,0,1,0,7,0,0,1,7);
        var caster = new FeatureGeometry.Part(MATERIAL,geometry(0),2,pose,new Object());
        var camera = top.ceroxe.mcvulkanrt.bridge.CameraFrame.create(1,256,256,
                new org.joml.Matrix4f().setPerspective(1,1,1000,.05f,true),new org.joml.Matrix4f(),8,8,32);
        var frame = new FeatureGeometry.Frame(0,0,0,List.of(caster),true);
        long[] firstMesh = {-1};
        try {
            top.ceroxe.mcvulkanrt.bridge.SealedSectionCellsTest.roomPublications((terrain,hidden) -> {
                assertTrue(scene.poll(frame,camera,null,terrain));
                var tx = SceneTransaction.builder(terrain.sequence());
                scene.synchronize(tx);
                var primitives = scene.primitives();
                var row = primitives.primitives().getFirst();
                assertEquals(hidden ? 0 : 2,row.visibilityMask());
                assertEquals(!hidden,row.castsShadow());
                if (firstMesh[0] == -1) firstMesh[0] = row.meshAssetId();
                else assertTrue(tx.build().upserts().meshes().isEmpty());
                assertEquals(firstMesh[0],row.meshAssetId());
                scene.submitted(primitives);
            });
        } finally { scene.close(); }
    }
    @Test void captureOwnerAndArrayRecreationStillFindExactImmutableResidentContent(){
        var scene=scene(4,4096,20);
        long id=update(scene,1,part(geometry(0),new Object(),0)).upserts().meshes().getFirst().id();
        update(scene,2);scene.submitted(scene.primitives());
        assertFalse(update(scene,3,part(geometry(0),new Object(),3)).hasChanges());
        assertEquals(id,scene.primitives().primitives().getFirst().meshAssetId());
        assertEquals(1,scene.residentMeshCount());scene.close();
    }
    @Test void aCapturedPartWithoutTheCasterMaskDoesNotKeepCasting(){
        var scene=scene(4,4096,20);var visible=part(geometry(0),new Object(),0);
        update(scene,1,visible);
        var hidden=new FeatureGeometry.Part(visible.material(),visible.vertices(),0,visible.transform(),visible.identity());
        assertFalse(update(scene,2,hidden).hasChanges());
        assertTrue(scene.primitives().isEmpty());assertEquals(1,scene.residentMeshCount());
        assertFalse(update(scene,3,visible).hasChanges());assertEquals(1,scene.primitives().size());scene.close();
    }
    @Test void idleAgeEvictsMeshAndItsLastMaterialThenReentryPublishesAgain(){
        var scene=scene(4,4096,2);var caster=part(geometry(0),new Object(),0);
        var first=update(scene,1,caster);long id=first.upserts().meshes().getFirst().id();
        long material=first.upserts().materials().getFirst().id();
        assertFalse(update(scene,2).hasChanges());assertFalse(update(scene,3).hasChanges());
        var expired=update(scene,4);
        assertEquals(1,expired.removals().meshIds().remaining());assertEquals(id,expired.removals().meshIds().get(0));
        assertEquals(material,expired.removals().materialIds().get(0));
        assertEquals(0,scene.residentMeshCount());assertEquals(0,scene.residentBytes());
        assertFalse(update(scene,5).hasChanges());
        var reentered=update(scene,6,caster);assertEquals(1,reentered.upserts().meshes().size());
        assertNotEquals(id,reentered.upserts().meshes().getFirst().id());scene.close();
    }
    @Test void meshCapacityEvictsLeastRecentlyIdleInsteadOfTheRecentlyReusedGeometry(){
        var scene=scene(2,4096,100);var a=part(geometry(0),new Object(),0);
        var b=part(geometry(.125f),new Object(),1);var c=part(geometry(.25f),new Object(),2);
        var first=update(scene,1,a,b);long aId=first.upserts().meshes().getFirst().id();
        update(scene,2,a);update(scene,3,b);
        var admitted=update(scene,4,c);
        assertEquals(aId,admitted.removals().meshIds().get(0));assertEquals(2,scene.residentMeshCount());
        assertFalse(update(scene,5,b).hasChanges());
        var reentered=update(scene,6,a);assertEquals(1,reentered.upserts().meshes().size());
        assertNotEquals(aId,reentered.upserts().meshes().getFirst().id());
        assertEquals(2,scene.residentMeshCount());assertEquals(1,scene.primitives().size());scene.close();
    }
    @Test void byteBudgetChargesTheWholePublishedGeometryEvenWhileItIsIdle(){
        var vertices=geometry(0);long bytes=vertices.bytes()+8L;
        var scene=scene(8,bytes,100);var a=part(vertices,new Object(),0);
        long id=update(scene,1,a).upserts().meshes().getFirst().id();assertEquals(bytes,scene.residentBytes());
        assertFalse(update(scene,2).hasChanges());assertEquals(bytes,scene.residentBytes());
        var next=update(scene,3,part(geometry(.25f),new Object(),0));
        assertEquals(id,next.removals().meshIds().get(0));
        assertEquals(1,scene.residentMeshCount());assertEquals(bytes,scene.residentBytes());scene.close();
    }
    @Test void activeSetCanExceedResidentBudgetWithoutDroppingAnyCaster(){
        var scene=scene(1,4096,100);var a=part(geometry(0),new Object(),0);var b=part(geometry(.25f),new Object(),1);
        var first=update(scene,1,a,b);
        assertEquals(2,first.upserts().meshes().size());assertFalse(first.removals().hasChanges());
        assertEquals(2,scene.primitives().size());assertEquals(2,scene.residentMeshCount());
        var next=update(scene,2,b);
        assertTrue(next.upserts().meshes().isEmpty());assertEquals(1,next.removals().meshIds().remaining());
        assertEquals(first.upserts().meshes().getFirst().id(),next.removals().meshIds().get(0));
        assertEquals(1,scene.residentMeshCount());assertEquals(1f,scene.primitives().primitives().getFirst().transform().element(3));scene.close();
    }
    @Test void oversizedActiveMeshIsPublishedAndItsIdleCopyIsEvicted(){
        var scene=scene(4,1,100);
        var first=update(scene,1,part(geometry(0),new Object(),0));
        assertEquals(1,first.upserts().meshes().size());assertEquals(1,scene.primitives().size());
        assertEquals(1,update(scene,2).removals().meshIds().remaining());
        assertTrue(scene.primitives().isEmpty());assertEquals(0,scene.residentMeshCount());assertEquals(0,scene.residentBytes());scene.close();
    }
    @Test void exclusiveDeformationOnReentryReusesTheResidentAllocationButPublishesNewContent(){
        var scene=scene(4,4096,100);Object owner=new Object();
        long id=update(scene,1,part(geometry(0),owner,0)).upserts().meshes().getFirst().id();
        update(scene,2);
        var changed=update(scene,3,part(geometry(Math.nextUp(0f)),owner,2));
        assertEquals(1,changed.upserts().meshes().size());
        assertEquals(Math.nextUp(0f),changed.upserts().meshes().getFirst().positions().get(0));
        assertEquals(id,changed.upserts().meshes().getFirst().id());assertFalse(changed.removals().hasChanges());
        assertEquals(changed.upserts().meshes().getFirst().id(),scene.primitives().primitives().getFirst().meshAssetId());
        assertFalse(update(scene,4,part(geometry(Math.nextUp(0f)),owner,2)).hasChanges());scene.close();
    }
    @Test void worldResetClearsActiveAndIdleAssetsAndDoesNotReacquireUnpublishedOldResources(){
        var scene=scene(4,4096,100);var caster=part(geometry(0),new Object(),0);
        update(scene,1,caster);update(scene,2);assertEquals(1,scene.residentMeshCount());
        scene.reset();assertEquals(0,scene.residentMeshCount());assertEquals(0,scene.residentBytes());assertTrue(scene.primitives().isEmpty());
        var empty=SceneTransaction.builder(3);assertFalse(scene.synchronize(empty));
        assertEquals(1,update(scene,4,caster).upserts().meshes().size());scene.close();
    }
    @Test void materialChangeOnReentryRetiresTheOldResident(){
        var scene=scene(4,4096,100);var vertices=geometry(0);Object owner=new Object();
        var first=update(scene,1,part(vertices,owner,0));long mesh=first.upserts().meshes().getFirst().id();
        long material=first.upserts().materials().getFirst().id();
        assertFalse(update(scene,2).hasChanges());assertTrue(scene.primitives().isEmpty());
        var switched=new FeatureGeometry.Part(new FeatureGeometry.Material(null,false,false),vertices,2,AffineTransform.identity(),owner);
        var changed=update(scene,3,switched);
        assertEquals(mesh,changed.removals().meshIds().get(0));assertEquals(material,changed.removals().materialIds().get(0));
        assertEquals(1,changed.upserts().meshes().size());assertEquals(1,changed.upserts().materials().size());
        assertEquals(changed.upserts().meshes().getFirst().id(),scene.primitives().primitives().getFirst().meshAssetId());scene.close();
    }
    @Test void sharedContentSurvivesOneOwnersDeformationAndTheOtherOwnersOmission(){
        var scene=scene(4,4096,100);var vertices=geometry(0);Object a=new Object(),b=new Object();
        long shared=update(scene,1,part(vertices,a,0),part(vertices,b,3)).upserts().meshes().getFirst().id();
        var deformed=part(geometry(.25f),a,0);
        var changed=update(scene,2,deformed);
        assertEquals(1,changed.upserts().meshes().size());assertFalse(changed.removals().hasChanges());
        assertEquals(1,scene.primitives().size());assertEquals(2,scene.residentMeshCount());
        assertFalse(update(scene,3,deformed,part(vertices,b,3)).hasChanges());
        assertEquals(shared,scene.primitives().primitives().getLast().meshAssetId());scene.close();
    }
}
