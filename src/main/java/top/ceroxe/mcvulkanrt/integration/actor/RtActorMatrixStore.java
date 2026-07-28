package top.ceroxe.mcvulkanrt.integration.actor;

import org.joml.Matrix4fc;

/** Actor-package flat matrix store; kept separate from transient presentation buffers. */
final class RtActorMatrixStore {
    private final float[] values;

    RtActorMatrixStore(int capacity) { values = new float[Math.multiplyExact(capacity, 16)]; }

    void write(int index, Matrix4fc matrix) {
        int o = index * 16;
        values[o] = matrix.m00(); values[o + 1] = matrix.m01();
        values[o + 2] = matrix.m02(); values[o + 3] = matrix.m03();
        values[o + 4] = matrix.m10(); values[o + 5] = matrix.m11();
        values[o + 6] = matrix.m12(); values[o + 7] = matrix.m13();
        values[o + 8] = matrix.m20(); values[o + 9] = matrix.m21();
        values[o + 10] = matrix.m22(); values[o + 11] = matrix.m23();
        values[o + 12] = matrix.m30(); values[o + 13] = matrix.m31();
        values[o + 14] = matrix.m32(); values[o + 15] = matrix.m33();
    }

    float element(int index, int element) {
        if (index < 0 || index >= values.length / 16 || element < 0 || element >= 16) {
            throw new IndexOutOfBoundsException("actor matrix element");
        }
        return values[index * 16 + element];
    }
}
