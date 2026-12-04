package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.vertex.CompactVectorArray;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TranslucentQuadSortingTest {
    @Test void decodesInterleavedPositionsAndUsesBothTriangles() {
        var points = decode(new float[][] {{1, 1, 6}, {-1, 1, 6}, {-1, -1, 6}, {0, 0, 1}});
        assertEquals(0, points.getX(1), 1e-6f);
        assertEquals(0, points.getY(1), 1e-6f);
        assertEquals(1, points.getZ(1), 1e-6f);
    }

    @Test void findsClosestPointOnCollapsedQuad() {
        var points = decode(new float[][] {{-2, 0, 3}, {-2, 0, 3}, {2, 0, 3}, {1, 0, 3}});
        assertEquals(0, points.getX(1), 1e-6f);
        assertEquals(3, points.getZ(1), 1e-6f);
    }

    private static CompactVectorArray decode(float[][] vertices) {
        int stride = 20;
        int positionOffset = 4;
        var buffer = ByteBuffer.allocate(8 + stride * 4).position(8);
        for (int i = 0; i < vertices.length; i++) {
            int start = buffer.position() + i * stride + positionOffset;
            for (int axis = 0; axis < 3; axis++) buffer.putFloat(start + axis * Float.BYTES, vertices[i][axis]);
        }
        var points = new CompactVectorArray(2);
        new TranslucentQuadSorting().decode(buffer, stride, positionOffset, points, 1, 1);
        assertEquals(8, buffer.position());
        return points;
    }
}
