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
    private long offers;
    private long coalesced;
    private long wakeups;
    private long backpressure;

    RtAuthorityBlockedSectionLedger(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("authority-blocked capacity must be positive");
        this.capacity = capacity;
        blocked = new Long2IntOpenHashMap(Math.min(capacity, 1 << 17));
        blocked.defaultReturnValue(-1);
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
        if (blocked.size() >= capacity) {
            backpressure++;
            return false;
        }
        blocked.put(sectionKey, 1);
        return true;
    }

    /** Removes a key only when a fresh G4 ready hint wakes it. */
    boolean wake(long sectionKey) {
        if (blocked.remove(sectionKey) == -1) return false;
        wakeups++;
        return true;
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

    long backpressure() {
        return backpressure;
    }

    long boundedPrimitivePayloadBytes() {
        return (long) capacity * (Long.BYTES + Integer.BYTES);
    }

    void clear() {
        blocked.clear();
    }
}
