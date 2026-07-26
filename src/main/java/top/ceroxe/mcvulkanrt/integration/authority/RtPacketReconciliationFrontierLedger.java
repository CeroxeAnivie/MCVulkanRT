package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * Bounded primitive FIFO of G3 packet-reconciliation frontiers, independently ordered per Chunk.
 *
 * <p>G3 may reconcile the same Chunk again before G4 consumes the previous content events. A
 * single value per Chunk therefore loses a real generation boundary. Fixed slots preserve every
 * boundary without allocating one object per packet burst or retaining Minecraft objects.</p>
 */
final class RtPacketReconciliationFrontierLedger {
    static final long MISSING = Long.MIN_VALUE;
    static final long SUPERSEDED = Long.MIN_VALUE + 1L;

    private static final byte FREE = 0;
    private static final byte RESERVED = 1;
    private static final byte QUEUED = 2;
    private static final int DEFAULT_MAP_CAPACITY = 1 << 13;

    private final int capacity;
    private final int[] remainingPackets;
    private final long[] finalGenerations;
    private final int[] nextSlots;
    private final byte[] states;
    private final Long2IntOpenHashMap headSlots;
    private final Long2IntOpenHashMap tailSlots;
    private final Long2IntOpenHashMap chunkDepths;
    private final RtAuthorityRegistryHealth health;

    private int freeHead;
    private int size;
    private int maximumSize;
    private int maximumChunkDepth;

    RtPacketReconciliationFrontierLedger(
            RtAuthorityRegistryHealth health,
            int capacity
    ) {
        if (capacity <= 0) throw new IllegalArgumentException("frontier capacity must be positive");
        this.health = health;
        this.capacity = capacity;
        this.remainingPackets = new int[capacity];
        this.finalGenerations = new long[capacity];
        this.nextSlots = new int[capacity];
        this.states = new byte[capacity];
        int mapCapacity = Math.min(capacity, DEFAULT_MAP_CAPACITY);
        this.headSlots = indexMap(mapCapacity);
        this.tailSlots = indexMap(mapCapacity);
        this.chunkDepths = new Long2IntOpenHashMap(mapCapacity);
        initializeFreeList();
    }

    /** Reserves capacity before G3 mutates the Chunk generation. */
    int reserve() {
        if (freeHead < 0) {
            health.failCapacity(capacity, (long) size + 1L);
            return -1;
        }
        int slot = freeHead;
        freeHead = nextSlots[slot];
        nextSlots[slot] = -1;
        states[slot] = RESERVED;
        size++;
        if (size > maximumSize) maximumSize = size;
        return slot;
    }

    void commit(int slot, long chunkKey, int packetCount, long finalGeneration) {
        requireState(slot, RESERVED);
        if (packetCount <= 0) throw new IllegalArgumentException("packet count must be positive");
        if (finalGeneration < 0L) throw new IllegalArgumentException("final generation must be non-negative");

        remainingPackets[slot] = packetCount;
        finalGenerations[slot] = finalGeneration;
        int tail = tailSlots.get(chunkKey);
        if (tail < 0) {
            headSlots.put(chunkKey, slot);
        } else {
            nextSlots[tail] = slot;
        }
        tailSlots.put(chunkKey, slot);
        states[slot] = QUEUED;

        int chunkDepth = chunkDepths.get(chunkKey) + 1;
        chunkDepths.put(chunkKey, chunkDepth);
        if (chunkDepth > maximumChunkDepth) maximumChunkDepth = chunkDepth;
    }

    void cancel(int slot) {
        requireState(slot, RESERVED);
        recycle(slot);
    }

    /**
     * Returns {@link #MISSING}, {@link #SUPERSEDED}, or the non-negative generation belonging to
     * the final packet in the oldest frontier for {@code chunkKey}.
     */
    long consume(long chunkKey) {
        int slot = headSlots.get(chunkKey);
        if (slot < 0) return MISSING;
        requireState(slot, QUEUED);

        int remaining = remainingPackets[slot] - 1;
        if (remaining > 0) {
            remainingPackets[slot] = remaining;
            return SUPERSEDED;
        }

        int next = nextSlots[slot];
        if (next < 0) {
            headSlots.remove(chunkKey);
            tailSlots.remove(chunkKey);
            chunkDepths.remove(chunkKey);
        } else {
            headSlots.put(chunkKey, next);
            chunkDepths.put(chunkKey, chunkDepths.get(chunkKey) - 1);
        }
        long generation = finalGenerations[slot];
        recycle(slot);
        return generation;
    }

    /** Invalidates only frontiers that still name the superseded Chunk generation. */
    int supersedeGeneration(long chunkKey, long generation) {
        if (generation <= 0L) return 0;
        int superseded = 0;
        int slot = headSlots.get(chunkKey);
        while (slot >= 0) {
            requireState(slot, QUEUED);
            if (finalGenerations[slot] == generation) {
                finalGenerations[slot] = SUPERSEDED;
                superseded++;
            }
            slot = nextSlots[slot];
        }
        return superseded;
    }

    boolean retainsGeneration(long chunkKey, long generation) {
        int slot = headSlots.get(chunkKey);
        while (slot >= 0) {
            requireState(slot, QUEUED);
            if (finalGenerations[slot] == generation) return true;
            slot = nextSlots[slot];
        }
        return false;
    }

    void clear() {
        headSlots.clear();
        tailSlots.clear();
        chunkDepths.clear();
        size = 0;
        initializeFreeList();
    }

    int size() {
        return size;
    }

    boolean isEmpty() {
        return size == 0;
    }

    int maximumSize() {
        return maximumSize;
    }

    int maximumChunkDepth() {
        return maximumChunkDepth;
    }

    private void recycle(int slot) {
        remainingPackets[slot] = 0;
        finalGenerations[slot] = 0L;
        states[slot] = FREE;
        nextSlots[slot] = freeHead;
        freeHead = slot;
        size--;
    }

    private void initializeFreeList() {
        for (int slot = 0; slot < capacity; slot++) {
            remainingPackets[slot] = 0;
            finalGenerations[slot] = 0L;
            states[slot] = FREE;
            nextSlots[slot] = slot + 1 < capacity ? slot + 1 : -1;
        }
        freeHead = 0;
    }

    private void requireState(int slot, byte expected) {
        if (slot < 0 || slot >= capacity || states[slot] != expected) {
            throw new IllegalStateException("frontier slot state mismatch");
        }
    }

    private static Long2IntOpenHashMap indexMap(int capacity) {
        Long2IntOpenHashMap map = new Long2IntOpenHashMap(capacity);
        map.defaultReturnValue(-1);
        return map;
    }
}
