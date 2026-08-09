package top.ceroxe.mcvulkanrt.integration.snapshot;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;

/** Fixed-memory, non-blocking lease pool. A versioned free-list head prevents stack ABA. */
final class RtSectionSnapshotPool {
    static final int HALO_EDGE = 18;
    static final int HALO_VOLUME = HALO_EDGE * HALO_EDGE * HALO_EDGE;
    static final int AO_EDGE = 20;
    static final int AO_VOLUME = AO_EDGE * AO_EDGE * AO_EDGE;
    static final int SECTION_EDGE = 16;
    static final int SECTION_VOLUME = SECTION_EDGE * SECTION_EDGE * SECTION_EDGE;
    static final int MODEL_TINTS = RtAssetResourceGeneration.MAX_TINTS_PER_BLOCK;
    static final int MAX_BLOCK_ENTITIES = SECTION_VOLUME;
    // RD32 contains close to 90k Section owners. Keep concurrent immutable ownership hard-bounded
    // while allowing the downstream worker lane to overlap captures. All-air admission acquires no
    // slot; bytesPerSlot()/boundedPoolBytes remain the authority as the primitive schema evolves.
    static final int DEFAULT_CAPACITY = 128;
    static final int MAX_CAPACITY = 256;

    private final Slot[] slots;
    private final AtomicLong freeHead;
    private final AtomicInteger activeLeases = new AtomicInteger();
    private final AtomicInteger maximumActiveLeases = new AtomicInteger();

    RtSectionSnapshotPool(int capacity) {
        if (capacity <= 0 || capacity > MAX_CAPACITY) {
            throw new IllegalArgumentException("snapshot pool capacity must be within [1, 256]");
        }
        slots = new Slot[capacity];
        for (int index = 0; index < capacity; index++) {
            Slot slot = new Slot(index);
            slot.nextFree = index + 1 < capacity ? index + 2 : 0;
            slots[index] = slot;
        }
        freeHead = new AtomicLong(packHead(0, 1));
    }

    Slot acquire(long leaseToken) {
        if (leaseToken <= 0L) throw new IllegalArgumentException("leaseToken must be positive");
        while (true) {
            long current = freeHead.getAcquire();
            int encodedIndex = headIndex(current);
            if (encodedIndex == 0) return null;
            Slot slot = slots[encodedIndex - 1];
            long next = packHead(headVersion(current) + 1L, slot.nextFree);
            if (!freeHead.compareAndSet(current, next)) continue;
            if (!slot.leaseToken.compareAndSet(0L, leaseToken)) {
                throw new IllegalStateException("free snapshot slot retained an active lease");
            }
            int active = activeLeases.incrementAndGet();
            maximumActiveLeases.accumulateAndGet(active, Math::max);
            return slot;
        }
    }

    boolean release(Slot slot, long leaseToken) {
        if (!slot.leaseToken.compareAndSet(leaseToken, 0L)) return false;
        // The lease stops existing at the token transition, before the slot becomes acquirable.
        // Counting here prevents a concurrent acquire from transiently inflating the peak by one.
        activeLeases.decrementAndGet();
        while (true) {
            long current = freeHead.getAcquire();
            slot.nextFree = headIndex(current);
            long next = packHead(headVersion(current) + 1L, slot.index + 1);
            if (freeHead.compareAndSet(current, next)) {
                return true;
            }
        }
    }

    int capacity() {
        return slots.length;
    }

    int activeLeases() {
        return activeLeases.getAcquire();
    }

    int maximumActiveLeases() {
        return maximumActiveLeases.getAcquire();
    }

    long bytesPerSlot() {
        return (long) Integer.BYTES * HALO_VOLUME * 3L
                + (long) Float.BYTES * HALO_VOLUME + HALO_VOLUME
                + AO_VOLUME + (long) Long.BYTES * ((AO_VOLUME + 63) / 64)
                + 6L * Float.BYTES
                + (long) Long.BYTES * SECTION_VOLUME
                + (long) Integer.BYTES * SECTION_VOLUME * MODEL_TINTS
                + (long) Integer.BYTES * SECTION_VOLUME * 3L
                + (long) Long.BYTES * MAX_BLOCK_ENTITIES
                + HALO_VOLUME + SECTION_VOLUME * 2L;
    }

    static int haloIndex(int localX, int localY, int localZ) {
        if (localX < -1 || localX > 16 || localY < -1 || localY > 16
                || localZ < -1 || localZ > 16) {
            throw new IndexOutOfBoundsException("halo coordinate must be within [-1, 16]");
        }
        return localX + 1 + (localY + 1) * HALO_EDGE + (localZ + 1) * HALO_EDGE * HALO_EDGE;
    }

    static int centerIndex(int localX, int localY, int localZ) {
        if ((localX | localY | localZ) < 0 || localX >= SECTION_EDGE
                || localY >= SECTION_EDGE || localZ >= SECTION_EDGE) {
            throw new IndexOutOfBoundsException("Section coordinate must be within [0, 15]");
        }
        return localX + localY * SECTION_EDGE + localZ * SECTION_EDGE * SECTION_EDGE;
    }

    static int aoIndex(int localX, int localY, int localZ) {
        if (localX < -2 || localX > 17 || localY < -2 || localY > 17
                || localZ < -2 || localZ > 17) {
            throw new IndexOutOfBoundsException("AO coordinate must be within [-2, 17]");
        }
        return localX + 2 + (localY + 2) * AO_EDGE + (localZ + 2) * AO_EDGE * AO_EDGE;
    }

    private static long packHead(long version, int encodedIndex) {
        if (encodedIndex < 0 || encodedIndex > 0xffff) {
            throw new IllegalArgumentException("free-list index exceeds the packed head range");
        }
        return encodedIndex | (version & 0x0000_ffff_ffff_ffffL) << 16;
    }

    private static int headIndex(long head) {
        return (int) (head & 0xffffL);
    }

    private static long headVersion(long head) {
        return head >>> 16;
    }

    static final class Slot {
        final int index;
        final AtomicLong leaseToken = new AtomicLong();
        final int[] voxels = new int[HALO_VOLUME * 3];
        final float[] shadeBrightness = new float[HALO_VOLUME];
        final byte[] shadingFlags = new byte[HALO_VOLUME];
        final byte[] aoTranslucency = new byte[AO_VOLUME];
        final long[] aoCoverage = new long[(AO_VOLUME + 63) / 64];
        final float[] cardinalLighting = new float[6];
        boolean ambientOcclusionEnabled;
        final long[] modelSeeds = new long[SECTION_VOLUME];
        final int[] modelTints = new int[SECTION_VOLUME * MODEL_TINTS];
        final int[] fluidSurface = new int[SECTION_VOLUME * 3];
        final byte[] modelTintCounts = new byte[SECTION_VOLUME];
        final long[] blockEntityPositions = new long[MAX_BLOCK_ENTITIES];
        final byte[] voxelCoverage = new byte[HALO_VOLUME];
        final byte[] centerCoverage = new byte[SECTION_VOLUME];
        final byte[] modelTintCoverage = new byte[SECTION_VOLUME];
        final byte[] fluidSurfaceCoverage = new byte[SECTION_VOLUME];
        int blockEntityCount;
        boolean emptyCenter;
        int nextFree;

        Slot(int index) {
            this.index = index;
        }
    }
}
