package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Stable block/resource lookup inputs for the frame-replaced cracking decal. */
final class RtBlockBreakingPayloadBuffer {
    private static final int CAPACITY = RtTransientKind.BLOCK_BREAKING.maximumPerFrame();
    private final long[] blockPositions = new long[CAPACITY];
    private final long[] modelSeeds = new long[CAPACITY];
    private final int[] blockStateIds = new int[CAPACITY];
    private final byte[] progress = new byte[CAPACITY];
    private final float[] offsets = new float[CAPACITY * 3];
    private int size;

    void clear() { size = 0; }

    boolean add(
            long blockPos, long modelSeed, int blockStateId, int progress,
            float offsetX, float offsetY, float offsetZ
    ) {
        if (size == CAPACITY) return false;
        if (blockStateId < 0 || progress < 0 || progress > 9
                || !Float.isFinite(offsetX) || !Float.isFinite(offsetY)
                || !Float.isFinite(offsetZ)) {
            throw new IllegalArgumentException("invalid block-breaking payload");
        }
        blockPositions[size] = blockPos;
        modelSeeds[size] = modelSeed;
        blockStateIds[size] = blockStateId;
        this.progress[size] = (byte) progress;
        int offset = size * 3;
        offsets[offset] = offsetX;
        offsets[offset + 1] = offsetY;
        offsets[offset + 2] = offsetZ;
        size++;
        return true;
    }

    int size() { return size; }
    long blockPosition(int index) { return blockPositions[index]; }
    long modelSeed(int index) { return modelSeeds[index]; }
    int blockStateId(int index) { return blockStateIds[index]; }
    int progress(int index) { return Byte.toUnsignedInt(progress[index]); }
    float offset(int index, int component) { return offsets[index * 3 + component]; }
    RtBlockBreakingPayloadSnapshot snapshot(int index) {
        if (index < 0 || index >= size) throw new IndexOutOfBoundsException(index);
        return new RtBlockBreakingPayloadSnapshot(
                blockPositions[index], modelSeeds[index], blockStateIds[index],
                Byte.toUnsignedInt(progress[index]), offsets[index * 3],
                offsets[index * 3 + 1], offsets[index * 3 + 2]
        );
    }
    long payloadBytes() {
        return size * (long) (2 * Long.BYTES + Integer.BYTES + Byte.BYTES + 3 * Float.BYTES);
    }
}
