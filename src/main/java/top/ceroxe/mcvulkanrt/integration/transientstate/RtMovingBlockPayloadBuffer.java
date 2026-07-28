package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.joml.Matrix4fc;

/** Immutable inputs needed to rebuild a moving block without retaining its live render state. */
final class RtMovingBlockPayloadBuffer {
    private static final int CAPACITY = RtTransientKind.MOVING_BLOCK.maximumPerFrame();
    private final RtMatrix4fStore transforms = new RtMatrix4fStore(CAPACITY);
    private final long[] blockPositions = new long[CAPACITY];
    private final long[] seedPositions = new long[CAPACITY];
    private final int[] blockStateIds = new int[CAPACITY];
    private final int[] packedLights = new int[CAPACITY];
    private final int[] outlineColors = new int[CAPACITY];
    private final int[] tintColors = new int[CAPACITY * 4];
    private final float[] cardinalLighting = new float[CAPACITY * 6];
    private int size;

    void clear() { size = 0; }

    boolean add(
            Matrix4fc transform, long blockPos, long seedPos, int blockStateId,
            int packedLight, int outlineColor,
            int grassTint, int foliageTint, int dryFoliageTint, int waterTint,
            float down, float up, float north, float south, float west, float east
    ) {
        if (size == CAPACITY) return false;
        if (blockStateId < 0 || !validPackedLight(packedLight)
                || !Float.isFinite(down) || !Float.isFinite(up)
                || !Float.isFinite(north) || !Float.isFinite(south)
                || !Float.isFinite(west) || !Float.isFinite(east)) {
            throw new IllegalArgumentException("invalid moving-block payload");
        }
        int index = size;
        transforms.write(index, transform);
        blockPositions[index] = blockPos;
        seedPositions[index] = seedPos;
        blockStateIds[index] = blockStateId;
        packedLights[index] = packedLight;
        outlineColors[index] = outlineColor;
        int tint = index * 4;
        tintColors[tint] = grassTint;
        tintColors[tint + 1] = foliageTint;
        tintColors[tint + 2] = dryFoliageTint;
        tintColors[tint + 3] = waterTint;
        int lighting = index * 6;
        cardinalLighting[lighting] = down;
        cardinalLighting[lighting + 1] = up;
        cardinalLighting[lighting + 2] = north;
        cardinalLighting[lighting + 3] = south;
        cardinalLighting[lighting + 4] = west;
        cardinalLighting[lighting + 5] = east;
        size++;
        return true;
    }

    int size() { return size; }

    long payloadBytes() {
        return size * (RtMatrix4fStore.bytesPerEntry() + 2L * Long.BYTES
                + 7L * Integer.BYTES + 6L * Float.BYTES);
    }

    private static boolean validPackedLight(int value) {
        int block = value >>> 4 & 0x0f;
        int sky = value >>> 20 & 0x0f;
        return value == (block << 4 | sky << 20);
    }
}
