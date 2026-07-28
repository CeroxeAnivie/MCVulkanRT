package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.joml.Matrix4fc;
import org.joml.Quaternionfc;

/** Entity-fire parameters before deterministic quad expansion. */
final class RtFirePayloadBuffer {
    private static final int CAPACITY = RtTransientKind.ENTITY_FIRE.maximumPerFrame();
    private final RtMatrix4fStore transforms = new RtMatrix4fStore(CAPACITY);
    private final float[] rotationX = new float[CAPACITY];
    private final float[] rotationY = new float[CAPACITY];
    private final float[] rotationZ = new float[CAPACITY];
    private final float[] rotationW = new float[CAPACITY];
    private final float[] width = new float[CAPACITY];
    private final float[] height = new float[CAPACITY];
    private final int[] packedLight = new int[CAPACITY];
    private int size;

    void clear() { size = 0; }

    boolean add(Matrix4fc transform, Quaternionfc rotation, float width, float height, int light) {
        if (size == CAPACITY) return false;
        if (rotation == null || !rotation.isFinite() || !Float.isFinite(width) || width <= 0.0F
                || !Float.isFinite(height) || height <= 0.0F || !validPackedLight(light)) {
            throw new IllegalArgumentException("invalid entity-fire payload");
        }
        int index = size;
        transforms.write(index, transform);
        rotationX[index] = rotation.x();
        rotationY[index] = rotation.y();
        rotationZ[index] = rotation.z();
        rotationW[index] = rotation.w();
        this.width[index] = width;
        this.height[index] = height;
        packedLight[index] = light;
        size++;
        return true;
    }

    int size() { return size; }

    RtFirePayloadSnapshot snapshot(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        return new RtFirePayloadSnapshot(
                transforms.snapshot(index), rotationX[index], rotationY[index],
                rotationZ[index], rotationW[index], width[index], height[index], packedLight[index]
        );
    }

    long payloadBytes() {
        return size * (RtMatrix4fStore.bytesPerEntry() + 6L * Float.BYTES + Integer.BYTES);
    }

    private static boolean validPackedLight(int value) {
        int block = value >>> 4 & 0x0f;
        int sky = value >>> 20 & 0x0f;
        return value == (block << 4 | sky << 20);
    }
}
