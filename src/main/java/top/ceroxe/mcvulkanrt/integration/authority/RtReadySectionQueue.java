package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/** Single-writer fixed intrusive FIFO with O(1) key coalescing and preferred removal. */
final class RtReadySectionQueue {
    static final long EMPTY = Long.MIN_VALUE;
    private static final int NO_SLOT = -1;

    private final long[] keys;
    private final int[] next;
    private final int[] previous;
    private final int[] freeStack;
    private final Long2IntOpenHashMap slotsByKey;
    private int freeSize;
    private int head = NO_SLOT;
    private int tail = NO_SLOT;
    private int scanCursor = NO_SLOT;
    private int size;
    private int maximumSize;
    private long offers;
    private long coalesced;
    private long polled;
    private long backpressure;

    RtReadySectionQueue(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("ready Section capacity must be positive");
        keys = new long[capacity];
        next = new int[capacity];
        previous = new int[capacity];
        freeStack = new int[capacity];
        slotsByKey = new Long2IntOpenHashMap(Math.min(capacity, 1 << 17));
        slotsByKey.defaultReturnValue(NO_SLOT);
        resetFreeStack();
    }

    boolean offer(long sectionKey) {
        offers++;
        if (slotsByKey.containsKey(sectionKey)) {
            coalesced++;
            return true;
        }
        if (freeSize == 0) {
            backpressure++;
            return false;
        }
        int slot = freeStack[--freeSize];
        keys[slot] = sectionKey;
        previous[slot] = tail;
        next[slot] = NO_SLOT;
        if (tail == NO_SLOT) head = slot;
        else next[tail] = slot;
        tail = slot;
        if (scanCursor == NO_SLOT) scanCursor = slot;
        slotsByKey.put(sectionKey, slot);
        size++;
        maximumSize = Math.max(maximumSize, size);
        return true;
    }

    long poll() {
        if (size == 0) return EMPTY;
        long key = removeSlot(head);
        polled++;
        return key;
    }

    /**
     * Removes the first FIFO entry that is not already authority-blocked. Blocked entries remain
     * in this queue as the sole ownership record, so a scan never performs poll/requeue churn.
     */
    long pollSkippingAuthorityBlocked(RtAuthorityRegistry registry, int scanLimit) {
        if (registry == null) throw new IllegalArgumentException("authority registry is required");
        if (scanLimit < 0) throw new IllegalArgumentException("ready scan limit must be non-negative");
        int slot = scanCursor == NO_SLOT ? head : scanCursor;
        int scanned = 0;
        while (slot != NO_SLOT && scanned < scanLimit) {
            long key = keys[slot];
            int nextSlot = next[slot];
            scanCursor = nextSlot == NO_SLOT ? head : nextSlot;
            if (!registry.sectionPresent(key) || !registry.snapshotAdmissionBlocked(key)) {
                long selected = removeSlot(slot);
                polled++;
                return selected;
            }
            slot = nextSlot;
            scanned++;
        }
        return EMPTY;
    }

    /**
     * Removes one known key while preserving FIFO order for every other pending hint. The indexed
     * intrusive links make this constant-time even with a large cold-start backlog.
     */
    long pollPreferred(long preferredKey) {
        if (size == 0 || preferredKey == EMPTY) return EMPTY;
        int slot = slotsByKey.get(preferredKey);
        if (slot == NO_SLOT) return EMPTY;
        long key = removeSlot(slot);
        polled++;
        return key;
    }

    void clear() {
        slotsByKey.clear();
        head = NO_SLOT;
        tail = NO_SLOT;
        scanCursor = NO_SLOT;
        size = 0;
        resetFreeStack();
    }

    int size() {
        return size;
    }

    int capacity() {
        return keys.length;
    }

    int maximumSize() {
        return maximumSize;
    }

    long offers() {
        return offers;
    }

    long coalesced() {
        return coalesced;
    }

    long polled() {
        return polled;
    }

    long backpressure() {
        return backpressure;
    }

    private long removeSlot(int slot) {
        long key = keys[slot];
        int before = previous[slot];
        int after = next[slot];
        if (before == NO_SLOT) head = after;
        else next[before] = after;
        if (after == NO_SLOT) tail = before;
        else previous[after] = before;
        if (scanCursor == slot) scanCursor = after == NO_SLOT ? head : after;
        if (slotsByKey.remove(key) != slot) {
            throw new IllegalStateException("ready Section index diverged from FIFO ownership");
        }
        freeStack[freeSize++] = slot;
        size--;
        if (size == 0) scanCursor = NO_SLOT;
        return key;
    }

    private void resetFreeStack() {
        freeSize = keys.length;
        for (int index = 0; index < keys.length; index++) freeStack[index] = index;
    }
}
