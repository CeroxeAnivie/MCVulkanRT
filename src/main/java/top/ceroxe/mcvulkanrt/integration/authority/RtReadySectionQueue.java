package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/** Single-writer fixed ring with key coalescing; one Section can occupy at most one slot. */
final class RtReadySectionQueue {
    static final long EMPTY = Long.MIN_VALUE;

    private final long[] keys;
    private final LongOpenHashSet pending;
    private int head;
    private int tail;
    private int size;
    private int maximumSize;
    private long offers;
    private long coalesced;
    private long polled;
    private long backpressure;

    RtReadySectionQueue(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("ready Section capacity must be positive");
        keys = new long[capacity];
        pending = new LongOpenHashSet(Math.min(capacity, 1 << 17));
    }

    boolean offer(long sectionKey) {
        offers++;
        if (pending.contains(sectionKey)) {
            coalesced++;
            return true;
        }
        if (size == keys.length) {
            backpressure++;
            return false;
        }
        pending.add(sectionKey);
        keys[tail] = sectionKey;
        tail = (tail + 1) % keys.length;
        size++;
        maximumSize = Math.max(maximumSize, size);
        return true;
    }

    long poll() {
        if (size == 0) return EMPTY;
        long key = keys[head];
        head = (head + 1) % keys.length;
        size--;
        pending.remove(key);
        polled++;
        return key;
    }

    void clear() {
        pending.clear();
        head = 0;
        tail = 0;
        size = 0;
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
}
