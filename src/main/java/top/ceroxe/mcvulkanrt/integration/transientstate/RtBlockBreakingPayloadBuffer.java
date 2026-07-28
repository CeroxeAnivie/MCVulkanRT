package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Stable block/resource lookup inputs for the frame-replaced cracking decal. */
final class RtBlockBreakingPayloadBuffer {
    private static final int CAPACITY = RtTransientKind.BLOCK_BREAKING.maximumPerFrame();
    private final long[] blockPositions = new long[CAPACITY];
    private final int[] blockStateIds = new int[CAPACITY];
    private final byte[] progress = new byte[CAPACITY];
    private int size;

    void clear() { size = 0; }

    boolean add(long blockPos, int blockStateId, int progress) {
        if (size == CAPACITY) return false;
        if (blockStateId < 0 || progress < 0 || progress > 9) {
            throw new IllegalArgumentException("invalid block-breaking payload");
        }
        blockPositions[size] = blockPos;
        blockStateIds[size] = blockStateId;
        this.progress[size] = (byte) progress;
        size++;
        return true;
    }

    int size() { return size; }
    long payloadBytes() { return size * (long) (Long.BYTES + Integer.BYTES + Byte.BYTES); }
}
