package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * Fixed-capacity coalescing delay heap for temporarily refused G5 captures. The client thread is
 * the sole writer; updates and cancellation are O(log N), and no tick scans the full registry.
 */
final class RtDeferredSectionQueue {
    static final long EMPTY = Long.MIN_VALUE;
    private static final int MAX_DEFERRALS = 30;
    private static final long MAX_DELAY_TICKS = 256L;

    private final long[] keys;
    private final long[] dueTicks;
    private final int[] deferrals;
    private final Long2IntOpenHashMap indexByKey;
    private int size;
    private int maximumSize;
    private int lastPolledDeferrals;
    private long offers;
    private long coalesced;
    private long polled;
    private long cancelled;
    private long backpressure;

    RtDeferredSectionQueue(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("deferred Section capacity must be positive");
        keys = new long[capacity];
        dueTicks = new long[capacity];
        deferrals = new int[capacity];
        indexByKey = new Long2IntOpenHashMap(Math.min(capacity, 1 << 17));
        indexByKey.defaultReturnValue(-1);
    }

    boolean defer(long sectionKey, long currentTick, int previousDeferrals) {
        if (previousDeferrals < 0) {
            throw new IllegalArgumentException("previous deferrals must be non-negative");
        }
        offers++;
        int nextDeferrals = Math.min(MAX_DEFERRALS, previousDeferrals + 1);
        long dueTick = saturatedAdd(currentTick, delayTicks(nextDeferrals));
        int index = indexByKey.get(sectionKey);
        if (index >= 0) {
            coalesced++;
            if (nextDeferrals > deferrals[index]) deferrals[index] = nextDeferrals;
            if (dueTick < dueTicks[index]) {
                dueTicks[index] = dueTick;
                siftUp(index);
            }
            return true;
        }
        if (size == keys.length) {
            backpressure++;
            return false;
        }
        int inserted = size++;
        keys[inserted] = sectionKey;
        dueTicks[inserted] = dueTick;
        deferrals[inserted] = nextDeferrals;
        indexByKey.put(sectionKey, inserted);
        siftUp(inserted);
        maximumSize = Math.max(maximumSize, size);
        return true;
    }

    long pollDue(long currentTick) {
        lastPolledDeferrals = 0;
        if (size == 0 || dueTicks[0] > currentTick) return EMPTY;
        long key = keys[0];
        lastPolledDeferrals = deferrals[0];
        removeAt(0);
        polled++;
        return key;
    }

    int cancel(long sectionKey) {
        int index = indexByKey.get(sectionKey);
        if (index < 0) return 0;
        int priorDeferrals = deferrals[index];
        removeAt(index);
        cancelled++;
        return priorDeferrals;
    }

    boolean contains(long sectionKey) {
        return indexByKey.get(sectionKey) >= 0;
    }

    void clear() {
        indexByKey.clear();
        size = 0;
        lastPolledDeferrals = 0;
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

    int lastPolledDeferrals() {
        return lastPolledDeferrals;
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

    long cancelled() {
        return cancelled;
    }

    long backpressure() {
        return backpressure;
    }

    long boundedPrimitivePayloadBytes() {
        // The exact map object layout is VM-specific and is cross-checked by JFR/NMT/histogram.
        return (long) keys.length * (Long.BYTES * 2L + Integer.BYTES);
    }

    private void removeAt(int index) {
        long removedKey = keys[index];
        indexByKey.remove(removedKey);
        int last = --size;
        if (index == last) return;
        keys[index] = keys[last];
        dueTicks[index] = dueTicks[last];
        deferrals[index] = deferrals[last];
        indexByKey.put(keys[index], index);
        if (index > 0 && less(index, parent(index))) siftUp(index);
        else siftDown(index);
    }

    private void siftUp(int start) {
        int index = start;
        while (index > 0) {
            int parent = parent(index);
            if (!less(index, parent)) break;
            swap(index, parent);
            index = parent;
        }
    }

    private void siftDown(int start) {
        int index = start;
        while (true) {
            int left = index * 2 + 1;
            if (left >= size) return;
            int right = left + 1;
            int child = right < size && less(right, left) ? right : left;
            if (!less(child, index)) return;
            swap(index, child);
            index = child;
        }
    }

    private boolean less(int first, int second) {
        int dueOrder = Long.compare(dueTicks[first], dueTicks[second]);
        return dueOrder < 0 || dueOrder == 0 && Long.compare(keys[first], keys[second]) < 0;
    }

    private void swap(int first, int second) {
        long key = keys[first];
        long due = dueTicks[first];
        int count = deferrals[first];
        keys[first] = keys[second];
        dueTicks[first] = dueTicks[second];
        deferrals[first] = deferrals[second];
        keys[second] = key;
        dueTicks[second] = due;
        deferrals[second] = count;
        indexByKey.put(keys[first], first);
        indexByKey.put(keys[second], second);
    }

    private static int parent(int index) {
        return (index - 1) >>> 1;
    }

    private static long delayTicks(int deferrals) {
        int shift = Math.min(8, Math.max(0, deferrals - 1));
        return Math.min(MAX_DELAY_TICKS, 1L << shift);
    }

    private static long saturatedAdd(long first, long second) {
        return first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second;
    }
}
