package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FeatureVerticesTest {
    private static final VertexFormat POSITION=VertexFormat.builder(0)
            .addAttribute("Position",GpuFormat.RGB32_FLOAT).build();

    @Test void rangeDecodeStartsAtVertexOffsetAndAppliesCameraOrigin(){
        var source=ByteBuffer.allocate(6*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<6;vertex++)source.putFloat(vertex).putFloat(vertex+1).putFloat(vertex+2);
        source.flip();

        var decoded=FeatureVertices.decodeRange(source,POSITION,PrimitiveTopology.TRIANGLES,3,3,10,20,30);

        assertArrayEquals(new float[]{13,24,35,14,25,36,15,26,37},decoded.positions());
        assertArrayEquals(new int[]{0,1,2},decoded.indices());
    }

    @Test void rangeDecodeRespectsSourcePositionAndRejectsTruncatedRange(){
        var source=ByteBuffer.allocate(4*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<4;vertex++)source.putFloat(vertex).putFloat(0).putFloat(0);
        source.flip();
        source.position(12);

        var decoded=FeatureVertices.decode(source,POSITION,PrimitiveTopology.TRIANGLES,3,0,0,0);

        assertArrayEquals(new float[]{1,0,0,2,0,0,3,0,0},decoded.positions());
        assertThrows(IllegalArgumentException.class,()->FeatureVertices.decodeRange(
                source,POSITION,PrimitiveTopology.TRIANGLES,1,3,0,0,0));
    }

    @Test void quadIndicesKeepMinecraftWinding(){
        var source=ByteBuffer.allocate(4*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<4;vertex++)source.putFloat(vertex).putFloat(0).putFloat(0);
        source.flip();

        var decoded=FeatureVertices.decode(source,POSITION,PrimitiveTopology.QUADS,4,0,0,0);

        assertArrayEquals(new int[]{0,1,2,2,3,0},decoded.indices());
    }

    @Test void repeatedDecodeKeepsImplicitTriangleIndicesEquivalent(){
        var source=ByteBuffer.allocate(6*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<6;vertex++)source.putFloat(vertex).putFloat(vertex+1).putFloat(vertex+2);
        source.flip();

        var first=FeatureVertices.decode(source,POSITION,PrimitiveTopology.TRIANGLES,6,0,0,0);
        var second=FeatureVertices.decode(source,POSITION,PrimitiveTopology.TRIANGLES,6,0,0,0);

        assertTrue(first.sameRtxptContent(second));
        assertArrayEquals(new int[]{0,1,2,3,4,5},first.indices());
        assertNotSame(first.indices(),second.indices());
        assertEquals(168,first.bytes());
    }

    @Test void generatedIndexCountDoesNotMaterializeIndices(){
        var source=ByteBuffer.allocate(4*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<4;vertex++)source.putFloat(vertex).putFloat(0).putFloat(0);
        source.flip();

        var decoded=FeatureVertices.decode(source,POSITION,PrimitiveTopology.QUADS,4,0,0,0);

        assertEquals(6,decoded.indexCount());
    }

    @Test void decodedRangeComparisonReusesOnlyExactAttributesAndOrigin(){
        var source=ByteBuffer.allocate(3*12).order(ByteOrder.LITTLE_ENDIAN);
        for(int vertex=0;vertex<3;vertex++)source.putFloat(vertex).putFloat(vertex+1).putFloat(vertex+2);
        source.flip();
        var decoded=FeatureVertices.decodeRange(source,POSITION,PrimitiveTopology.TRIANGLES,0,3,4,5,6);

        assertTrue(decoded.matchesRange(source,POSITION,PrimitiveTopology.TRIANGLES,0,3,4,5,6));
        assertFalse(decoded.matchesRange(source,POSITION,PrimitiveTopology.TRIANGLES,0,3,4,5,7));
        source.putFloat(0,99);
        assertFalse(decoded.matchesRange(source,POSITION,PrimitiveTopology.TRIANGLES,0,3,4,5,6));
    }

    @Test void localBoundsAreCopiedWithoutExposingTheCachedArray(){
        var source=ByteBuffer.allocate(3*12).order(ByteOrder.LITTLE_ENDIAN);
        source.putFloat(-2).putFloat(4).putFloat(1).putFloat(3).putFloat(-1).putFloat(8).putFloat(0).putFloat(2).putFloat(-4).flip();
        var decoded=FeatureVertices.decode(source,POSITION,PrimitiveTopology.TRIANGLES,3,0,0,0);
        var bounds=new double[6];decoded.copyLocalBounds(bounds);
        assertArrayEquals(new double[]{-2,-1,-4,3,4,8},bounds);
        bounds[0]=100;
        decoded.copyLocalBounds(bounds);
        assertEquals(-2,bounds[0]);
    }
}
