package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FeatureQuadBoundsTest {
    private static FeatureVertices decode(float[] positions, PrimitiveTopology topology) {
        var source = ByteBuffer.allocate(positions.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        source.asFloatBuffer().put(positions);
        return FeatureVertices.decode(source, DefaultVertexFormat.POSITION, topology, positions.length / 3,
                -0.0, -0.0, -0.0);
    }

    private static void assertScalarBounds(FeatureVertices vertices) {
        double[] expected = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        float[] xyz = vertices.positions();
        for (int i = 0; i < xyz.length; i++) {
            int axis = i % 3;
            expected[axis] = Math.min(expected[axis], xyz[i]);
            expected[axis + 3] = Math.max(expected[axis + 3], xyz[i]);
        }
        double[] actual = new double[6];
        vertices.copyLocalBounds(actual);
        for (int i = 0; i < actual.length; i++) {
            assertEquals(Double.doubleToRawLongBits(expected[i]), Double.doubleToRawLongBits(actual[i]));
        }
    }

    @Test void oppositeCornersOnlyCoverSomeAxes() {
        // X repeats across each edge, Y has both extremes off the first diagonal,
        // and Z would pick the wrong zero if the comparison ignored its sign bit.
        float[] face = {4, 0, 0f, 4, -7, -0f, -2, 1, 0f, -2, 9, -0f};
        assertScalarBounds(decode(face, PrimitiveTopology.QUADS));
    }

    @Test void mixedFaceStreamsMatchTheOriginalReductionBitForBit() {
        var random = new Random(1122);
        for (int batch = 0; batch < 512; batch++) {
            float[] faces = new float[12 * (1 + random.nextInt(32))];
            for (int i = 0; i < faces.length; i += 12) {
                for (int axis = 0; axis < 3; axis++) {
                    float a = finiteValue(random), c = finiteValue(random);
                    int j = i + axis;
                    faces[j] = a;
                    faces[j + 6] = c;
                    switch (random.nextInt(3)) {
                        case 0 -> { faces[j + 3] = a; faces[j + 9] = c; }
                        case 1 -> { faces[j + 3] = c; faces[j + 9] = a; }
                        default -> { faces[j + 3] = finiteValue(random); faces[j + 9] = finiteValue(random); }
                    }
                }
            }
            assertScalarBounds(decode(faces, PrimitiveTopology.QUADS));
        }
    }

    private static float finiteValue(Random random) {
        float value = Float.intBitsToFloat(random.nextInt());
        return Float.isFinite(value) ? value : -0f;
    }

    @Test void emptyTrianglesAndExplicitIndicesKeepScalarSemantics() {
        assertScalarBounds(decode(new float[0], PrimitiveTopology.QUADS));
        assertScalarBounds(decode(new float[]{-0f, 0f, -1, 0f, -0f, 3, 0f, 2, 8}, PrimitiveTopology.TRIANGLES));
        var explicit = new FeatureVertices(new float[]{-0f, 0, Float.NaN, 0f, Float.POSITIVE_INFINITY, 4,
                1, -1, 7, 2, 3, 8}, new float[0], new float[0], new float[0], new int[4], new int[]{0, 1, 2});
        assertScalarBounds(explicit);
        assertThrows(IllegalArgumentException.class,
                () -> decode(new float[]{0,0,0, 0,0,0, Float.NaN,0,0, 0,0,0}, PrimitiveTopology.QUADS));
    }
}
