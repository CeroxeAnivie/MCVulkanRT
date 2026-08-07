package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.joml.Matrix4fc;

/** Flat, bounded matrix storage shared by typed transient buffers. */
final class RtMatrix4fStore {
    private static final int COMPONENTS = 16;
    private final float[] values;

    RtMatrix4fStore(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("matrix capacity must be positive");
        values = new float[Math.multiplyExact(capacity, COMPONENTS)];
    }

    void write(int index, Matrix4fc matrix) {
        if (matrix == null || !matrix.isFinite()) {
            throw new IllegalArgumentException("transient transform must be finite");
        }
        int offset = Math.multiplyExact(index, COMPONENTS);
        values[offset] = matrix.m00();
        values[offset + 1] = matrix.m01();
        values[offset + 2] = matrix.m02();
        values[offset + 3] = matrix.m03();
        values[offset + 4] = matrix.m10();
        values[offset + 5] = matrix.m11();
        values[offset + 6] = matrix.m12();
        values[offset + 7] = matrix.m13();
        values[offset + 8] = matrix.m20();
        values[offset + 9] = matrix.m21();
        values[offset + 10] = matrix.m22();
        values[offset + 11] = matrix.m23();
        values[offset + 12] = matrix.m30();
        values[offset + 13] = matrix.m31();
        values[offset + 14] = matrix.m32();
        values[offset + 15] = matrix.m33();
    }

    float[] snapshot(int index) {
        float[] copy = new float[COMPONENTS];
        System.arraycopy(values, index * COMPONENTS, copy, 0, COMPONENTS);
        return copy;
    }

    float value(int index, int component) {
        if (component < 0 || component >= COMPONENTS) throw new IndexOutOfBoundsException(component);
        return values[Math.addExact(Math.multiplyExact(index, COMPONENTS), component)];
    }

    static long bytesPerEntry() {
        return COMPONENTS * (long) Float.BYTES;
    }

}
