package top.ceroxe.mcvulkanrt.bridge;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelPartCaptureCacheTest {
    private static final FeatureGeometry.Material MATERIAL=new FeatureGeometry.Material(null,true,false);
    private static FeatureVertices vertices(){
        return new FeatureVertices(new float[]{0,0,0,1,0,0,0,1,0},new float[0],new float[0],new float[0],
                new int[]{-1,-1,-1},new int[]{0,1,2});
    }

    @Test void stableDrawReusesImmutableRecordAcrossFrames(){
        var cache=new ModelPartGeometry.BakedVariants();var owner=new Object();var vertices=vertices();var matrix=new Matrix4f();
        var first=cache.capture(owner,MATERIAL,vertices,matrix,10,20,30,1);
        for(int frame=2;frame<4096;frame++)assertSame(first,cache.capture(owner,MATERIAL,vertices,matrix,10,20,30,frame));
        assertEquals(10,first.transform().element(3));assertEquals(20,first.transform().element(7));assertEquals(30,first.transform().element(11));
    }

    @Test void occurrenceOwnerMaterialAndPartRemainDistinct(){
        var cache=new ModelPartGeometry.BakedVariants();var owner=new Object();var vertices=vertices();var matrix=new Matrix4f();
        var first=cache.capture(owner,MATERIAL,vertices,matrix,0,0,0,1);
        var second=cache.capture(owner,MATERIAL,vertices,matrix,0,0,0,1);
        assertNotSame(first.identity(),second.identity());
        assertSame(first,cache.capture(owner,MATERIAL,vertices,matrix,0,0,0,2));
        assertSame(second,cache.capture(owner,MATERIAL,vertices,matrix,0,0,0,2));
        assertNotSame(first.identity(),cache.capture(new Object(),MATERIAL,vertices,matrix,0,0,0,2).identity());
        assertNotSame(first.identity(),cache.capture(owner,new FeatureGeometry.Material(null,false,false),vertices,matrix,0,0,0,2).identity());
        assertNotSame(first.identity(),new ModelPartGeometry.BakedVariants().capture(owner,MATERIAL,vertices,matrix,0,0,0,2).identity());
    }

    @Test void exactPoseAndVertexChangesDoNotMutatePreviouslyPublishedFrames(){
        var cache=new ModelPartGeometry.BakedVariants();var owner=new Object();var vertices=vertices();var matrix=new Matrix4f();
        var first=cache.capture(owner,MATERIAL,vertices,matrix,1,2,3,1);
        var moved=cache.capture(owner,MATERIAL,vertices,matrix,Math.nextUp(1f),2,3,2);
        assertNotSame(first,moved);assertSame(first.identity(),moved.identity());
        assertEquals(1,first.transform().element(3));assertEquals(Math.nextUp(1f),moved.transform().element(3));
        matrix.m00(-1f);
        var reflected=cache.capture(owner,MATERIAL,vertices,matrix,Math.nextUp(1f),2,3,3);
        assertEquals(1,first.transform().element(0));assertEquals(-1,reflected.transform().element(0));
        var changedVertices=vertices();
        var changed=cache.capture(owner,MATERIAL,changedVertices,matrix,Math.nextUp(1f),2,3,4);
        assertSame(reflected.transform(),changed.transform());assertSame(changedVertices,changed.vertices());assertSame(vertices,first.vertices());
        matrix.m00(0);
        assertThrows(IllegalArgumentException.class,()->cache.capture(owner,MATERIAL,vertices,matrix,0,0,0,5));
    }
}
