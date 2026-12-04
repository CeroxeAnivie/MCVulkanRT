package top.ceroxe.mcvulkanrt.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.CompactVectorArray;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

class TerrainFaceSplitTest {
    private static final int STRIDE = 28;
    private static final int LIGHT = 0x00F000F0;
    private static final float[] CROSSING = {0, 0, 2, 0, 2, 2, 4, 2, 2, 4, 0, 2,
            2, 0, 0, 2, 2, 0, 2, 2, 4, 2, 0, 4};

    @Test void fragmentsPreserveAreaWindingAndUvAcrossTheOriginalDiagonal() {
        var split = TerrainFaceSplit.split(encode(CROSSING), CROSSING, new CompactVectorArray(2));
        assertNotNull(split);
        var vertices = ByteBuffer.wrap(split.vertices()).order(ByteOrder.nativeOrder());
        float area = 0;
        for (int face : split.layout().rasterFaces()) {
            if (face < 2) continue;
            int a = face * 4 * STRIDE;
            int b = a + STRIDE, c = b + STRIDE;
            float dy1 = vertices.getFloat(b + 4) - vertices.getFloat(a + 4);
            float dz1 = vertices.getFloat(b + 8) - vertices.getFloat(a + 8);
            float dy2 = vertices.getFloat(c + 4) - vertices.getFloat(a + 4);
            float dz2 = vertices.getFloat(c + 8) - vertices.getFloat(a + 8);
            float signedArea = (dy1 * dz2 - dz1 * dy2) * 0.5f;
            assertTrue(signedArea > 0);
            area += signedArea;
            for (int vertex = a; vertex <= c; vertex += STRIDE) {
                assertEquals(2f, vertices.getFloat(vertex));
                assertEquals(vertices.getFloat(vertex + 8) / 4, vertices.getFloat(vertex + 16));
                assertEquals(vertices.getFloat(vertex + 4) / 2, vertices.getFloat(vertex + 20));
                assertEquals(LIGHT, vertices.getInt(vertex + 24));
            }
        }
        assertEquals(8f, area);
    }

    @Test void leavesFacesWithVaryingLightmapValuesIntact() {
        var vertices = encode(CROSSING);
        vertices.putInt(24, 0x00E000E0);
        vertices.putInt(4 * STRIDE + 24, 0x00E000E0);
        assertNull(TerrainFaceSplit.split(vertices, CROSSING, new CompactVectorArray(2)));
    }

    private static ByteBuffer encode(float[] positions) {
        var vertices = ByteBuffer.allocate(positions.length / 3 * STRIDE).order(ByteOrder.nativeOrder());
        for (int i = 0; i < positions.length; i += 3) {
            vertices.putFloat(positions[i]).putFloat(positions[i + 1]).putFloat(positions[i + 2]);
            vertices.putInt(0x80FFFFFF).putFloat(positions[i + 2] / 4).putFloat(positions[i + 1] / 2).putInt(LIGHT);
        }
        return vertices.flip();
    }
}
