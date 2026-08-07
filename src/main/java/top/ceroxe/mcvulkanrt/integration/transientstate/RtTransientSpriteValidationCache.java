package top.ceroxe.mcvulkanrt.integration.transientstate;

import java.util.Arrays;

/** Fixed generation-local epoch table avoiding repeated sprite/texture lookups per quad. */
final class RtTransientSpriteValidationCache {
    private static final int CAPACITY = 1 << 16;
    private final int[] epochs = new int[CAPACITY];
    private int epoch;

    void beginFrame() {
        if (epoch == Integer.MAX_VALUE) {
            Arrays.fill(epochs, 0);
            epoch = 1;
        } else {
            epoch++;
        }
    }

    boolean contains(int spriteId) {
        return spriteId >= 0 && spriteId < CAPACITY && epochs[spriteId] == epoch;
    }

    boolean add(int spriteId) {
        if (spriteId < 0 || spriteId >= CAPACITY) return false;
        epochs[spriteId] = epoch;
        return true;
    }

    long retainedBytes() {
        return (long) epochs.length * Integer.BYTES;
    }
}
