package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.joml.Matrix4fc;

/** Final shadow-piece bounds; vanilla itself only consumes {@code shapeBelow.bounds()}. */
final class RtShadowPayloadBuffer {
    private static final int CAPACITY = RtTransientKind.ENTITY_SHADOW.maximumPerFrame();
    private final RtMatrix4fStore transforms = new RtMatrix4fStore(CAPACITY);
    private final float[] values = new float[CAPACITY * 10];
    private int size;

    void clear() { size = 0; }

    boolean add(
            Matrix4fc transform, float radius,
            float relativeX, float relativeY, float relativeZ,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            float alpha
    ) {
        if (size == CAPACITY) return false;
        if (!Float.isFinite(radius) || radius <= 0.0F
                || !Float.isFinite(relativeX) || !Float.isFinite(relativeY)
                || !Float.isFinite(relativeZ) || !Float.isFinite(alpha)
                || alpha < 0.0F || alpha > 1.0F
                || !Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
                || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)
                || !Float.isFinite((float) minX) || !Float.isFinite((float) minY)
                || !Float.isFinite((float) minZ) || !Float.isFinite((float) maxX)
                || !Float.isFinite((float) maxZ)
                || minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("invalid entity-shadow payload");
        }
        int index = size;
        transforms.write(index, transform);
        int offset = index * 10;
        values[offset] = radius;
        values[offset + 1] = relativeX;
        values[offset + 2] = relativeY;
        values[offset + 3] = relativeZ;
        values[offset + 4] = (float) minX;
        values[offset + 5] = (float) minY;
        values[offset + 6] = (float) minZ;
        values[offset + 7] = (float) maxX;
        values[offset + 8] = (float) maxZ;
        values[offset + 9] = alpha;
        size++;
        return true;
    }

    int size() { return size; }
    float transform(int index, int component) { return transforms.value(index, component); }
    float radius(int index) { return values[index * 10]; }
    float relativeX(int index) { return values[index * 10 + 1]; }
    float relativeY(int index) { return values[index * 10 + 2]; }
    float relativeZ(int index) { return values[index * 10 + 3]; }
    float minX(int index) { return values[index * 10 + 4]; }
    float minY(int index) { return values[index * 10 + 5]; }
    float minZ(int index) { return values[index * 10 + 6]; }
    float maxX(int index) { return values[index * 10 + 7]; }
    float maxZ(int index) { return values[index * 10 + 8]; }
    float alpha(int index) { return values[index * 10 + 9]; }

    RtShadowPayloadSnapshot snapshot(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        int offset = index * 10;
        return new RtShadowPayloadSnapshot(
                transforms.snapshot(index), values[offset], values[offset + 1],
                values[offset + 2], values[offset + 3], values[offset + 4],
                values[offset + 5], values[offset + 6], values[offset + 7],
                values[offset + 8], values[offset + 9]
        );
    }

    long payloadBytes() {
        return size * (RtMatrix4fStore.bytesPerEntry() + 10L * Float.BYTES);
    }
}
