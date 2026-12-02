package top.ceroxe.mcvulkanrt.renderer;

import org.junit.jupiter.api.Test;
import top.ceroxe.mcvulkanrt.bridge.FeatureGeometry;
import top.ceroxe.mcvulkanrt.bridge.FeatureVertices;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import static org.junit.jupiter.api.Assertions.*;

class ResidentFeatureGeometryTest {
    private static final FeatureGeometry.Material MATERIAL=new FeatureGeometry.Material(null,true,false);
    private static FeatureVertices geometry(int[] colors){
        return new FeatureVertices(new float[]{0,0,0,1,0,0,0,1,0},new float[0],new float[0],new float[0],colors,new int[]{0,1,2});
    }
    @Test void exactContentCheckRejectsAHashCollision(){
        var residents=new ResidentFeatureGeometry(new ResidentFeatureGeometry.Limits(4,4096,10));residents.begin(1);
        var vertices=geometry(new int[]{-1,-1,-1});var collision=geometry(new int[]{-1,0,-32});
        assertEquals(vertices.captureHash(),collision.captureHash());
        var first=residents.resolve(1,MATERIAL,vertices,null,false);residents.retain(first);
        var other=residents.resolve(1,MATERIAL,collision,null,false);residents.retain(other);
        assertNotEquals(first.id,other.id);assertEquals(2,residents.size());
        var transaction=SceneTransaction.builder(1);assertTrue(residents.publish(transaction,null));
        assertEquals(2,transaction.build().upserts().meshes().size());
    }
    @Test void imageChargePersistsWithIdleGeometryAndIsReleasedWithItsLastMesh(){
        var residents=new ResidentFeatureGeometry(new ResidentFeatureGeometry.Limits(4,4096,2));residents.begin(1);
        var mesh=residents.resolve(1,MATERIAL,geometry(new int[]{-1,-1,-1}),null,false);residents.retain(mesh);
        residents.imageBytes(1,256);long charged=residents.bytes();assertEquals(mesh.bytes+256,charged);
        residents.publish(SceneTransaction.builder(1),null);
        residents.begin(2);residents.release(mesh,null);residents.trim();
        assertEquals(charged,residents.bytes());assertTrue(residents.hasMaterial(1));
        residents.begin(4);residents.trim();assertEquals(0,residents.bytes());assertFalse(residents.hasMaterial(1));
        var removal=SceneTransaction.builder(4);assertTrue(residents.publish(removal,null));
        assertEquals(mesh.id,removal.build().removals().meshIds().get(0));
    }
    @Test void materialBytesCanForceAnIdleMeshOutBeforeTheMeshCountLimit(){
        var residents=new ResidentFeatureGeometry(new ResidentFeatureGeometry.Limits(4,128,100));residents.begin(1);
        var mesh=residents.resolve(1,MATERIAL,geometry(new int[]{-1,-1,-1}),null,false);residents.retain(mesh);
        residents.imageBytes(1,256);assertTrue(residents.overBudget());
        residents.release(mesh,null);residents.trim();
        assertFalse(residents.overBudget());assertEquals(0,residents.size());assertEquals(0,residents.bytes());
        assertFalse(residents.publish(SceneTransaction.builder(1),null));
    }
    @Test void zeroIdleLifetimeKeepsNoDormantGeometry(){
        var residents=new ResidentFeatureGeometry(new ResidentFeatureGeometry.Limits(4,4096,0));residents.begin(1);
        var mesh=residents.resolve(1,MATERIAL,geometry(new int[]{-1,-1,-1}),null,false);residents.retain(mesh);
        residents.publish(SceneTransaction.builder(1),null);
        residents.release(mesh,null);residents.trim();assertEquals(0,residents.size());
        var removal=SceneTransaction.builder(2);assertTrue(residents.publish(removal,null));
        assertEquals(mesh.id,removal.build().removals().meshIds().get(0));
    }
    @Test void negativeLimitsAreRejected(){
        assertThrows(IllegalArgumentException.class,()->new ResidentFeatureGeometry.Limits(-1,1,1));
        assertThrows(IllegalArgumentException.class,()->new ResidentFeatureGeometry.Limits(1,-1,1));
        assertThrows(IllegalArgumentException.class,()->new ResidentFeatureGeometry.Limits(1,1,-1));
    }
}
