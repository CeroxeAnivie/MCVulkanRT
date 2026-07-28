package top.ceroxe.mcvulkanrt.integration.actor;

/**
 * Allocation-free per-frame occurrence counter for repeated model/material submissions.
 *
 * <p>The table grows only at a new scene high-water mark and then reuses epoch-stamped primitive
 * arrays. Exact-key comparison follows the hash, so collisions cannot merge distinct submits.</p>
 */
final class RtActorModelOccurrenceTable {
    private static final int INITIAL_CAPACITY = 1 << 11;
    private static final int MAX_CAPACITY = 1 << 17;

    private byte[] ownerKinds = new byte[INITIAL_CAPACITY];
    private long[] ownerKeys = new long[INITIAL_CAPACITY];
    private int[] modelIds = new int[INITIAL_CAPACITY];
    private int[] renderTypeIds = new int[INITIAL_CAPACITY];
    private int[] spriteIds = new int[INITIAL_CAPACITY];
    private int[] counts = new int[INITIAL_CAPACITY];
    private int[] stamps = new int[INITIAL_CAPACITY];
    private int epoch = 1;
    private int size;

    void beginFrame() {
        size = 0;
        if (epoch == Integer.MAX_VALUE) {
            java.util.Arrays.fill(stamps, 0);
            epoch = 1;
        } else {
            epoch++;
        }
    }

    int next(
            RtActorModelOwnerKind kind,
            long ownerKey,
            int modelId,
            int renderTypeId,
            int spriteId
    ) {
        if (kind == null || modelId < 0 || renderTypeId < 0 || spriteId < -1) {
            throw new IllegalArgumentException("invalid model occurrence identity");
        }
        if ((size + 1L) * 2L > stamps.length) grow();
        return insert(kind, ownerKey, modelId, renderTypeId, spriteId);
    }

    int retainedPrimitiveBytes() {
        return Math.multiplyExact(
                stamps.length,
                Byte.BYTES + Long.BYTES + 6 * Integer.BYTES
        );
    }

    private int insert(
            RtActorModelOwnerKind kind,
            long ownerKey,
            int modelId,
            int renderTypeId,
            int spriteId
    ) {
        byte kindOrdinal = (byte) kind.ordinal();
        int mask = stamps.length - 1;
        int slot = mix(ownerKey, kindOrdinal, modelId, renderTypeId, spriteId) & mask;
        while (stamps[slot] == epoch) {
            if (ownerKinds[slot] == kindOrdinal && ownerKeys[slot] == ownerKey
                    && modelIds[slot] == modelId && renderTypeIds[slot] == renderTypeId
                    && spriteIds[slot] == spriteId) {
                int occurrence = counts[slot];
                if (occurrence == Integer.MAX_VALUE) {
                    throw new IllegalStateException("model occurrence exhausted");
                }
                counts[slot] = occurrence + 1;
                return occurrence;
            }
            slot = (slot + 1) & mask;
        }
        stamps[slot] = epoch;
        ownerKinds[slot] = kindOrdinal;
        ownerKeys[slot] = ownerKey;
        modelIds[slot] = modelId;
        renderTypeIds[slot] = renderTypeId;
        spriteIds[slot] = spriteId;
        counts[slot] = 1;
        size++;
        return 0;
    }

    private void grow() {
        int oldCapacity = stamps.length;
        if (oldCapacity == MAX_CAPACITY) {
            throw new IllegalStateException("model occurrence capacity exhausted");
        }
        byte[] oldOwnerKinds = ownerKinds;
        long[] oldOwnerKeys = ownerKeys;
        int[] oldModelIds = modelIds;
        int[] oldRenderTypeIds = renderTypeIds;
        int[] oldSpriteIds = spriteIds;
        int[] oldCounts = counts;
        int[] oldStamps = stamps;
        int oldEpoch = epoch;

        int capacity = oldCapacity << 1;
        ownerKinds = new byte[capacity];
        ownerKeys = new long[capacity];
        modelIds = new int[capacity];
        renderTypeIds = new int[capacity];
        spriteIds = new int[capacity];
        counts = new int[capacity];
        stamps = new int[capacity];
        epoch = 1;
        int oldSize = size;
        size = 0;
        for (int slot = 0; slot < oldCapacity; slot++) {
            if (oldStamps[slot] != oldEpoch) continue;
            reinsert(
                    oldOwnerKinds[slot], oldOwnerKeys[slot], oldModelIds[slot],
                    oldRenderTypeIds[slot], oldSpriteIds[slot], oldCounts[slot]
            );
        }
        if (size != oldSize) throw new IllegalStateException("model occurrence rehash diverged");
    }

    private void reinsert(
            byte kind,
            long ownerKey,
            int modelId,
            int renderTypeId,
            int spriteId,
            int count
    ) {
        int mask = stamps.length - 1;
        int slot = mix(ownerKey, kind, modelId, renderTypeId, spriteId) & mask;
        while (stamps[slot] == epoch) slot = (slot + 1) & mask;
        stamps[slot] = epoch;
        ownerKinds[slot] = kind;
        ownerKeys[slot] = ownerKey;
        modelIds[slot] = modelId;
        renderTypeIds[slot] = renderTypeId;
        spriteIds[slot] = spriteId;
        counts[slot] = count;
        size++;
    }

    private static int mix(
            long ownerKey,
            byte kind,
            int modelId,
            int renderTypeId,
            int spriteId
    ) {
        long value = ownerKey ^ (ownerKey >>> 33);
        value ^= (long) modelId * 0x9E3779B97F4A7C15L;
        value ^= (long) renderTypeId * 0xC2B2AE3D27D4EB4FL;
        value ^= (long) (spriteId + 1) * 0x165667B19E3779F9L;
        value ^= (long) kind * 0x85EBCA77C2B2AE63L;
        value ^= value >>> 29;
        value *= 0x9FB21C651E98DF25L;
        return (int) (value ^ value >>> 32);
    }
}
