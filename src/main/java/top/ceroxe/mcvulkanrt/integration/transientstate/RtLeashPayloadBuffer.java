package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.joml.Matrix4fc;

/** Compact leash curve endpoints, offset and endpoint lighting. */
final class RtLeashPayloadBuffer {
    private static final int CAPACITY = RtTransientKind.ENTITY_LEASH.maximumPerFrame();
    private final RtMatrix4fStore transforms = new RtMatrix4fStore(CAPACITY);
    private final double[] vectors = new double[CAPACITY * 9];
    private final byte[] blockStart = new byte[CAPACITY];
    private final byte[] blockEnd = new byte[CAPACITY];
    private final byte[] skyStart = new byte[CAPACITY];
    private final byte[] skyEnd = new byte[CAPACITY];
    private final byte[] slack = new byte[CAPACITY];
    private int size;

    void clear() { size = 0; }

    boolean add(
            Matrix4fc transform,
            double offsetX, double offsetY, double offsetZ,
            double startX, double startY, double startZ,
            double endX, double endY, double endZ,
            int startBlockLight, int endBlockLight, int startSkyLight, int endSkyLight,
            boolean slack
    ) {
        if (size == CAPACITY) return false;
        if (!Double.isFinite(offsetX) || !Double.isFinite(offsetY) || !Double.isFinite(offsetZ)
                || !Double.isFinite(startX) || !Double.isFinite(startY) || !Double.isFinite(startZ)
                || !Double.isFinite(endX) || !Double.isFinite(endY) || !Double.isFinite(endZ)
                || !light(startBlockLight) || !light(endBlockLight)
                || !light(startSkyLight) || !light(endSkyLight)) {
            throw new IllegalArgumentException("invalid entity-leash payload");
        }
        int index = size;
        transforms.write(index, transform);
        int vector = index * 9;
        vectors[vector] = offsetX;
        vectors[vector + 1] = offsetY;
        vectors[vector + 2] = offsetZ;
        vectors[vector + 3] = startX;
        vectors[vector + 4] = startY;
        vectors[vector + 5] = startZ;
        vectors[vector + 6] = endX;
        vectors[vector + 7] = endY;
        vectors[vector + 8] = endZ;
        blockStart[index] = (byte) startBlockLight;
        blockEnd[index] = (byte) endBlockLight;
        skyStart[index] = (byte) startSkyLight;
        skyEnd[index] = (byte) endSkyLight;
        this.slack[index] = (byte) (slack ? 1 : 0);
        size++;
        return true;
    }

    int size() { return size; }

    float transform(int index, int component) { return transforms.value(index, component); }
    double offsetX(int index) { return vectors[index * 9]; }
    double offsetY(int index) { return vectors[index * 9 + 1]; }
    double offsetZ(int index) { return vectors[index * 9 + 2]; }
    double startX(int index) { return vectors[index * 9 + 3]; }
    double startY(int index) { return vectors[index * 9 + 4]; }
    double startZ(int index) { return vectors[index * 9 + 5]; }
    double endX(int index) { return vectors[index * 9 + 6]; }
    double endY(int index) { return vectors[index * 9 + 7]; }
    double endZ(int index) { return vectors[index * 9 + 8]; }
    int startBlockLight(int index) { return Byte.toUnsignedInt(blockStart[index]); }
    int endBlockLight(int index) { return Byte.toUnsignedInt(blockEnd[index]); }
    int startSkyLight(int index) { return Byte.toUnsignedInt(skyStart[index]); }
    int endSkyLight(int index) { return Byte.toUnsignedInt(skyEnd[index]); }
    boolean slack(int index) { return slack[index] != 0; }

    RtLeashPayloadSnapshot snapshot(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        int vector = index * 9;
        return new RtLeashPayloadSnapshot(
                transforms.snapshot(index),
                vectors[vector], vectors[vector + 1], vectors[vector + 2],
                vectors[vector + 3], vectors[vector + 4], vectors[vector + 5],
                vectors[vector + 6], vectors[vector + 7], vectors[vector + 8],
                Byte.toUnsignedInt(blockStart[index]), Byte.toUnsignedInt(blockEnd[index]),
                Byte.toUnsignedInt(skyStart[index]), Byte.toUnsignedInt(skyEnd[index]),
                slack[index] != 0
        );
    }

    long payloadBytes() {
        return size * (RtMatrix4fStore.bytesPerEntry() + 9L * Double.BYTES + 5L * Byte.BYTES);
    }

    private static boolean light(int value) { return value >= 0 && value <= 15; }
}
