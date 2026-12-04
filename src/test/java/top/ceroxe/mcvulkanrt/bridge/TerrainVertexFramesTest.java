package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainVertexFramesTest {
    private static ByteBuffer vertices(float... positions) {
        var data = ByteBuffer.allocate(positions.length / 3 * 28).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < positions.length / 3; i++)
            for (int a = 0; a < 3; a++) data.putFloat(i * 28 + a * 4, positions[i * 3 + a]);
        return data;
    }
    private static float[] constant(float x, float y, float z) {
        return new float[]{x,y,z,x,y,z,x,y,z,x,y,z};
    }
    private static ByteBuffer face() { return vertices(0,0,0, 1,0,0, 1,1,0, 0,1,0); }

    @Test void capturePreservesFinalNativeFloatValuesAndTransfersOwnership() {
        var capture = new TerrainVertexFrames.Capture();
        float x = .3456789f, y = -.8765432f, z = 2.375f;
        capture.vertex(0,x,y,z);
        var first = capture.finish(1);
        assertEquals(Float.floatToRawIntBits(x),Float.floatToRawIntBits(first[0]));
        assertEquals(Float.floatToRawIntBits(y),Float.floatToRawIntBits(first[1]));
        assertEquals(Float.floatToRawIntBits(z),Float.floatToRawIntBits(first[2]));
        capture.vertex(0,1,0,0);
        assertEquals(z,first[2],"A new native mesh must not mutate the previous snapshot");
        assertArrayEquals(new float[]{1,0,0},capture.finish(1));
    }

    @Test void missingOrInvalidNativeNormalsRemainGeometricFallbackSentinels() {
        var capture = new TerrainVertexFrames.Capture();
        capture.vertex(1,Float.NaN,1,0);
        capture.vertex(3,0,0,1);
        assertArrayEquals(new float[]{0,0,0, 0,0,0, 0,0,0, 0,0,1},capture.finish(4));
        assertSame(TerrainVertexFrames.EMPTY,TerrainVertexFrames.borrow(null,face(),4,true));
    }

    @Test void omitOnlyNormalsProvedParallelToRealNondegenerateNativeTriangles() {
        var frames=TerrainVertexFrames.borrow(constant(0,0,1),face(),4,true);
        assertSame(TerrainVertexFrames.EMPTY,frames);
        assertEquals(0,frames.bytes());
        // Opposite winding is also equivalent: the existing shader face-forwards
        // both authored and geometric normals towards the same primary ray.
        assertSame(TerrainVertexFrames.EMPTY,TerrainVertexFrames.borrow(constant(0,0,-1),face(),4,true));
    }

    @Test void preserveSlopedSmoothAndExplicitlyIndexedNormalsWithoutSplittingVertices() {
        var authored = constant(.3f,.4f,.5f);
        var smooth=TerrainVertexFrames.borrow(authored,face(),4,true);
        assertTrue(smooth.hasAuthoredNormals());
        assertEquals(48,smooth.bytes());
        assertEquals(.3f,smooth.normal(0,0));
        assertTrue(TerrainVertexFrames.borrow(constant(0,0,1),vertices(0,0,0,1,0,0,1,1,.5f,0,1,0),4,true).hasAuthoredNormals());
        assertTrue(TerrainVertexFrames.borrow(constant(0,0,1),face(),4,false).hasAuthoredNormals());
        int[] indices={0,1,2,2,3,0};
        long[] materials={1,1};
        var mesh=smooth.adoptMesh(7,new float[]{0,0,0,1,0,0,1,1,0,0,1,0},new float[0],new float[0],new int[0],indices,materials);
        assertEquals(4,mesh.vertexCount());
        assertEquals(2,mesh.triangleCount());
        assertEquals(12,mesh.normals().remaining());
        assertEquals(0,mesh.tangents().remaining(),"Shadow shader has no tangent consumer");
        for(int i=0;i<indices.length;i++)assertEquals(indices[i],mesh.triangleIndices().get(i));
        indices[0]=2;
        materials[0]=7;
        assertEquals(0,mesh.triangleIndices().get(0));
        assertEquals(1,mesh.triangleMaterialIds().get(0));
        assertEquals(.5f,mesh.normals().get(2));
    }

    @Test void degenerateGeometryMustRetainTheOnlyAvailableAuthoredDirection() {
        assertTrue(TerrainVertexFrames.borrow(constant(0,0,1),vertices(0,0,0,1,0,0,2,0,0,3,0,0),4,true).hasAuthoredNormals());
        assertTrue(TerrainVertexFrames.borrow(constant(0,0,1),vertices(0,0,0,1,0,0,1,1,0,2,2,0),4,true).hasAuthoredNormals());
    }

    @Test void compactCaptureKeepsExactAxisAndFloatFallbackSemantics() {
        var capture=new TerrainVertexFrames.Capture();
        for(int i=0;i<4;i++)capture.vertex(i,0,0,-1);
        assertSame(TerrainVertexFrames.EMPTY,capture.finishTerrain(face(),4,true));
        for(int i=0;i<4;i++)capture.vertex(i,0,0,1);
        assertTrue(capture.finishTerrain(vertices(0,0,0,1,0,0,2,0,0,3,0,0),4,true).hasAuthoredNormals());
        capture.vertex(0,0,0,1);
        capture.vertex(2,Math.nextUp(.3f),-0f,1);
        capture.vertex(3,0,1,0);
        var mixed=capture.finishTerrain(face(),4,false);
        assertEquals(1,mixed.normal(0,2));
        assertEquals(0,mixed.normal(1,2));
        assertEquals(Math.nextUp(.3f),mixed.normal(2,0));
        assertEquals(Float.floatToRawIntBits(-0f),Float.floatToRawIntBits(mixed.normal(2,1)));
        assertEquals(1,mixed.normal(3,1));
    }

    @Test void signedZeroAxesStayCompactAndPreserveEveryRawFloatOnFallback() throws Exception {
        var capture = new TerrainVertexFrames.Capture();
        float[][] normals = {{1,-0f,0},{-1,0,-0f},{-0f,1,-0f},{0,-1,-0f},
                {-0f,0,1},{0,-0f,-1},{-0f,-0f,-0f}};
        for (int i=0;i<normals.length;i++) capture.vertex(i,normals[i][0],normals[i][1],normals[i][2]);
        var storage = TerrainVertexFrames.Capture.class.getDeclaredField("values");
        storage.setAccessible(true);
        assertNull(storage.get(capture),"Signed-zero axes must not allocate float capture storage");
        var exact = capture.finish(normals.length);
        for (int i=0;i<normals.length;i++) for (int axis=0;axis<3;axis++)
            assertEquals(Float.floatToRawIntBits(normals[i][axis]),Float.floatToRawIntBits(exact[i*3+axis]));
        for (int i=0;i<4;i++) capture.vertex(i,i%2==0?-0f:0f,-0f,1);
        assertSame(TerrainVertexFrames.EMPTY,capture.finishTerrain(face(),4,true));
        capture.vertex(0,-0f,1,-0f);
        capture.vertex(1,.3f,-0f,.7f);
        var mixed = capture.finish(2);
        assertEquals(Float.floatToRawIntBits(-0f),Float.floatToRawIntBits(mixed[0]));
        assertEquals(Float.floatToRawIntBits(-0f),Float.floatToRawIntBits(mixed[2]));
        assertEquals(.3f,mixed[3]);
        assertEquals(Float.floatToRawIntBits(-0f),Float.floatToRawIntBits(mixed[4]));
    }

    @Test void repeatedArbitraryNormalsStayCompactUntilSelectedForExport() {
        var capture=new TerrainVertexFrames.Capture();
        float x=Math.nextUp(.3f),y=-0f,z=.9539392f;
        for(int vertex=0;vertex<4096;vertex++)capture.vertex(vertex,x,y,z);
        var frames=capture.finishTerrain(ByteBuffer.allocate(0),4096,false);
        assertTrue(frames.hasAuthoredNormals());
        assertTrue(frames.bytes()<4200,"A repeated float triple must not expand the whole compiled section");
        for(int vertex:new int[]{0,1023,4095})for(int axis=0;axis<3;axis++)
            assertEquals(Float.floatToRawIntBits(new float[]{x,y,z}[axis]),Float.floatToRawIntBits(frames.normal(vertex,axis)));
        var selected=new TerrainVertexFrames.Capture();
        for(int vertex=0;vertex<4;vertex++)selected.vertex(vertex,x,y,z);
        var asset=selected.finishTerrain(face(),4,true).adoptMesh(1,new float[]{0,0,0,1,0,0,1,1,0,0,1,0},
                new float[0],new float[0],new int[0],new int[]{0,1,2,2,3,0},new long[]{1,1});
        for(int vertex=0;vertex<4;vertex++)for(int axis=0;axis<3;axis++)
            assertEquals(Float.floatToRawIntBits(new float[]{x,y,z}[axis]),Float.floatToRawIntBits(asset.normals().get(vertex*3+axis)));
    }

    @Test void compactAndOverflowCapturePreserveRawValuesGapsAndOverwrites() {
        for(int count:new int[]{128,1024}) {
            var random=new java.util.Random(4201);var expected=new float[count*3];
            var capture=new TerrainVertexFrames.Capture();
            for(int vertex=0;vertex<count;vertex++) {
                if(vertex%11==0)continue;
                for(int axis=0;axis<3;axis++)expected[vertex*3+axis]=random.nextFloat()*2-1;
                capture.vertex(vertex,expected[vertex*3],expected[vertex*3+1],expected[vertex*3+2]);
            }
            expected[3]=-0f;expected[4]=1;expected[5]=-0f;capture.vertex(1,-0f,1,-0f);
            var frames=capture.finishTerrain(ByteBuffer.allocate(0),count,false);
            for(int vertex=0;vertex<count;vertex++)for(int axis=0;axis<3;axis++)
                assertEquals(Float.floatToRawIntBits(expected[vertex*3+axis]),Float.floatToRawIntBits(frames.normal(vertex,axis)));
        }
    }

    @Test void rejectCaptureCountMismatchInsteadOfSilentlyDroppingAuthoredData() {
        assertThrows(IllegalArgumentException.class,()->TerrainVertexFrames.borrow(new float[3],face(),4,true));
        var capture=new TerrainVertexFrames.Capture();capture.vertex(3,0,0,1);
        assertThrows(IllegalArgumentException.class,()->capture.finish(3));
    }
}
