package top.ceroxe.mcvulkanrt.integration.capture;

import com.mojang.blaze3d.PrimitiveTopology;

/** Pure topology conversion shared by runtime capture and host Oracle tests. */
final class RtPreparedGeometryTopology {
    private RtPreparedGeometryTopology() {
    }

    static boolean triangular(PrimitiveTopology topology) {
        return topology == PrimitiveTopology.TRIANGLES || topology == PrimitiveTopology.QUADS
                || topology == PrimitiveTopology.TRIANGLE_STRIP
                || topology == PrimitiveTopology.TRIANGLE_FAN;
    }

    static int[] triangleIndices(PrimitiveTopology topology, int vertices) {
        if (topology == null || vertices < 0) {
            throw new IllegalArgumentException("prepared topology input is invalid");
        }
        return switch (topology) {
            case TRIANGLES -> triangles(vertices);
            case QUADS -> quads(vertices);
            case TRIANGLE_STRIP -> strip(vertices);
            case TRIANGLE_FAN -> fan(vertices);
            default -> new int[0];
        };
    }

    private static int[] triangles(int vertices) {
        if (vertices % 3 != 0) {
            throw new IllegalArgumentException("triangle vertex count is invalid");
        }
        int[] output = new int[vertices];
        for (int index = 0; index < vertices; index++) output[index] = index;
        return output;
    }

    private static int[] quads(int vertices) {
        if (vertices % 4 != 0) {
            throw new IllegalArgumentException("quad vertex count is invalid");
        }
        int[] output = new int[Math.multiplyExact(vertices / 4, 6)];
        int cursor = 0;
        for (int base = 0; base < vertices; base += 4) {
            output[cursor++] = base;
            output[cursor++] = base + 1;
            output[cursor++] = base + 2;
            output[cursor++] = base;
            output[cursor++] = base + 2;
            output[cursor++] = base + 3;
        }
        return output;
    }

    private static int[] strip(int vertices) {
        if (vertices < 3) return new int[0];
        int[] output = new int[Math.multiplyExact(vertices - 2, 3)];
        int cursor = 0;
        for (int index = 0; index < vertices - 2; index++) {
            output[cursor++] = (index & 1) == 0 ? index : index + 1;
            output[cursor++] = (index & 1) == 0 ? index + 1 : index;
            output[cursor++] = index + 2;
        }
        return output;
    }

    private static int[] fan(int vertices) {
        if (vertices < 3) return new int[0];
        int[] output = new int[Math.multiplyExact(vertices - 2, 3)];
        int cursor = 0;
        for (int index = 1; index < vertices - 1; index++) {
            output[cursor++] = 0;
            output[cursor++] = index;
            output[cursor++] = index + 1;
        }
        return output;
    }
}
