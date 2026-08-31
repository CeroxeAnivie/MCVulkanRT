package top.ceroxe.mcvulkanrt.semantic;

import java.util.HashMap;
import java.util.Map;

/**
 * Bounded producer/consumer lifetime proof for semantic resources.
 * A close request is not retirement: the consumer must acknowledge the exact
 * generation after its submission has completed.  This small ledger is kept
 * independent from native handles so it can be tested without a device.
 */
public final class SemanticResourceRetirement {
    private final int capacity;
    private final Map<Long, Long> pending = new HashMap<>();

    public SemanticResourceRetirement(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("retirement capacity must be positive");
        this.capacity = capacity;
    }

    public synchronized void request(long resourceId, long generation) {
        if (resourceId <= 0L || generation <= 0L) throw new IllegalArgumentException("invalid retirement identity");
        Long existing = pending.get(resourceId);
        if (existing != null && existing.longValue() != generation) {
            throw new IllegalStateException("resource retirement generation changed while pending");
        }
        if (existing == null && pending.size() >= capacity) throw new IllegalStateException("retirement ledger bound exceeded");
        pending.put(resourceId, generation);
    }

    public synchronized boolean acknowledge(long resourceId, long generation) {
        Long expected = pending.get(resourceId);
        if (expected == null || expected.longValue() != generation) return false;
        pending.remove(resourceId);
        return true;
    }

    public synchronized boolean canRetire(long resourceId, long generation) {
        Long expected = pending.get(resourceId);
        return expected != null && expected.longValue() == generation;
    }

    public synchronized int pendingCount() { return pending.size(); }
}
