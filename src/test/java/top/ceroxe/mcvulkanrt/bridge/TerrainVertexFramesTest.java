package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import top.ceroxe.rt.renderer.api.MeshAsset;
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
        var mesh=smooth.applyTo(MeshAsset.builder(7,new float[]{0,0,0,1,0,0,1,1,0,0,1,0},indices,new long[]{1,1})).build();
        assertEquals(4,mesh.vertexCount());
        assertEquals(2,mesh.triangleCount());
        assertEquals(12,mesh.normals().remaining());
        assertEquals(0,mesh.tangents().remaining(),"Shadow shader has no tangent consumer");
        for(int i=0;i<indices.length;i++)assertEquals(indices[i],mesh.triangleIndices().get(i));
        assertEquals(.5f,mesh.normals().get(2));
    }

    @Test void degenerateGeometryMustRetainTheOnlyAvailableAuthoredDirection() {
        assertTrue(TerrainVertexFrames.borrow(constant(0,0,1),vertices(0,0,0,1,0,0,2,0,0,3,0,0),4,true).hasAuthoredNormals());
        assertTrue(TerrainVertexFrames.borrow(constant(0,0,1),vertices(0,0,0,1,0,0,1,1,0,2,2,0),4,true).hasAuthoredNormals());
    }

    @Test void rejectCaptureCountMismatchInsteadOfSilentlyDroppingAuthoredData() {
        assertThrows(IllegalArgumentException.class,()->TerrainVertexFrames.borrow(new float[3],face(),4,true));
        var capture=new TerrainVertexFrames.Capture();capture.vertex(3,0,0,1);
        assertThrows(IllegalArgumentException.class,()->capture.finish(3));
    }
}
