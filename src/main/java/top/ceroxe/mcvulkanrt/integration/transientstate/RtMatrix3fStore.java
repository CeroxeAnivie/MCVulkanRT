package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.joml.Matrix3fc;

/** Flat, bounded normal-matrix storage; no live PoseStack state escapes extraction. */
final class RtMatrix3fStore {
    private static final int COMPONENTS = 9;
    private final float[] values;

    RtMatrix3fStore(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("matrix capacity must be positive");
        values = new float[Math.multiplyExact(capacity, COMPONENTS)];
    }

    void write(int index, Matrix3fc matrix) {
        if (matrix == null || !matrix.isFinite()) {
            throw new IllegalArgumentException("transient normal transform must be finite");
        }
        int offset = Math.multiplyExact(index, COMPONENTS);
        values[offset] = matrix.m00();
        values[offset + 1] = matrix.m01();
        values[offset + 2] = matrix.m02();
        values[offset + 3] = matrix.m10();
        values[offset + 4] = matrix.m11();
        values[offset + 5] = matrix.m12();
        values[offset + 6] = matrix.m20();
        values[offset + 7] = matrix.m21();
        values[offset + 8] = matrix.m22();
    }

    float value(int index, int component) {
        if (component < 0 || component >= COMPONENTS) throw new IndexOutOfBoundsException(component);
        return values[Math.addExact(Math.multiplyExact(index, COMPONENTS), component)];
    }

    float[] snapshot(int index) {
        float[] copy = new float[COMPONENTS];
        System.arraycopy(values, index * COMPONENTS, copy, 0, COMPONENTS);
        return copy;
    }

    static long bytesPerEntry() {
        return COMPONENTS * (long) Float.BYTES;
    }

}
