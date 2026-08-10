package top.ceroxe.mcvulkanrt.integration.authority;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * Bounded event-woken set for Sections whose exact G4 owner is not ready yet.
 *
 * <p>These keys must not share the generic capture delay heap: a delayed retry has no
 * relationship to the owner event that will make the Section admissible and can therefore turn
 * one pending light/chunk event into thousands of repeated polls. The G4 ready queue remains the
 * wake-up source; this ledger only suppresses duplicate work until that source offers the key
 * again.</p>
 */
final class RtAuthorityBlockedSectionLedger {
    private final int capacity;
    private final Long2IntOpenHashMap blocked;
    private final long[] blockedKeys;
    private final boolean[] occupied;
    private final int[] freeSlots;
    private int freeSize;
    private int scanCursor;
    private long offers;
    private long coalesced;
    private long wakeups;
    private long suppressedWakeups;
    private long backpressure;

    RtAuthorityBlockedSectionLedger(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("authority-blocked capacity must be positive");
        this.capacity = capacity;
        blocked = new Long2IntOpenHashMap(Math.min(capacity, 1 << 17));
        blocked.defaultReturnValue(-1);
        blockedKeys = new long[capacity];
        occupied = new boolean[capacity];
        freeSlots = new int[capacity];
        resetFreeSlots();
    }

    boolean block(long sectionKey) {
        if (sectionKey == RtReadySectionQueue.EMPTY) {
            throw new IllegalArgumentException("authority-blocked Section key must be valid");
        }
        offers++;
        if (blocked.containsKey(sectionKey)) {
            coalesced++;
            return true;
        }
        if (freeSize == 0) {
            backpressure++;
            return false;
        }
        int slot = freeSlots[--freeSize];
        blockedKeys[slot] = sectionKey;
        occupied[slot] = true;
        blocked.put(sectionKey, slot);
        return true;
    }

    /** Removes a key only when a fresh G4 ready hint wakes it. */
    boolean wake(long sectionKey) {
        int slot = blocked.remove(sectionKey);
        if (slot == -1) return false;
        releaseSlot(slot);
        wakeups++;
        return true;
    }

    /**
     * Records a ready hint that arrived while the exact authority barrier is still unchanged.
     * The key remains owned by this ledger until a later hint observes the barrier cleared.
     */
    boolean suppress(long sectionKey) {
        if (!blocked.containsKey(sectionKey)) return false;
        suppressedWakeups++;
        return true;
    }

    /**
     * Wakes a bounded batch whose owner barrier has actually cleared. Ready hints can be consumed
     * before G3/G4 drains, so relying on a future hint would strand those exact keys forever.
     * The fixed slot table keeps this maintenance allocation-free and preserves a hard scan bound.
     */
    int wakeUnblocked(
            RtAuthorityRegistry registry, long[] destination, int maximum, int scanLimit
    ) {
        if (registry == null || destination == null) {
            throw new IllegalArgumentException("authority wake scan requires registry and destination");
        }
        if (maximum < 0 || maximum > destination.length || scanLimit < 0) {
            throw new IllegalArgumentException("authority wake scan limit is outside destination bounds");
        }
        if (maximum == 0 || scanLimit == 0 || blocked.isEmpty()) return 0;
        int woken = 0;
        int scanned = 0;
        while (scanned < Math.min(capacity, scanLimit) && woken < maximum) {
            int slot = scanCursor;
            scanCursor = (scanCursor + 1) % capacity;
            scanned++;
            if (!occupied[slot]) continue;
            long sectionKey = blockedKeys[slot];
            if (registry.sectionPresent(sectionKey)
                    && registry.snapshotAdmissionBlocked(sectionKey)) continue;
            if (blocked.remove(sectionKey) != slot) {
                throw new IllegalStateException("authority-blocked index diverged from slot ownership");
            }
            releaseSlot(slot);
            wakeups++;
            destination[woken++] = sectionKey;
        }
        return woken;
    }

    boolean contains(long sectionKey) {
        return blocked.containsKey(sectionKey);
    }

    int size() {
        return blocked.size();
    }

    long offers() {
        return offers;
    }

    long coalesced() {
        return coalesced;
    }

    long wakeups() {
        return wakeups;
    }

    long suppressedWakeups() {
        return suppressedWakeups;
    }

    long backpressure() {
        return backpressure;
    }

    long boundedPrimitivePayloadBytes() {
        return (long) capacity * (Long.BYTES + Integer.BYTES);
    }

    long firstKey() {
        if (blocked.isEmpty()) return RtReadySectionQueue.EMPTY;
        return blocked.keySet().iterator().nextLong();
    }

    void clear() {
        blocked.clear();
        java.util.Arrays.fill(occupied, false);
        scanCursor = 0;
        resetFreeSlots();
    }

    private void releaseSlot(int slot) {
        if (!occupied[slot]) {
            throw new IllegalStateException("authority-blocked slot was released twice");
        }
        occupied[slot] = false;
        freeSlots[freeSize++] = slot;
    }

    private void resetFreeSlots() {
        freeSize = capacity;
        // block() pops from the end of this stack. Seed it in reverse so the first live entries
        // occupy the low slots covered by the bounded wake scan. Allocating at the far end of a
        // large fixed table made a real G7 debt invisible for hundreds of ticks even after G4 had
        // cleared; the ledger then looked stuck while its owner predicate was already satisfied.
        for (int index = 0; index < capacity; index++) freeSlots[index] = capacity - 1 - index;
    }
}
