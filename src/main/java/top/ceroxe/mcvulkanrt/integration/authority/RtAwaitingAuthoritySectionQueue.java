package top.ceroxe.mcvulkanrt.integration.authority;

/**
 * Sections whose local ready hint raced unrelated ordered G3/G4 input.
 *
 * <p>Unlike capture backpressure, these keys have no time-based due date. The pipeline polls this
 * bounded coalescing queue only after the registry's global snapshot-admission debt reaches zero,
 * preventing repeated 27-neighbor stamp attempts while preserving hints that might not be emitted
 * again after unrelated world input drains.</p>
 */
final class RtAwaitingAuthoritySectionQueue {
    private final RtReadySectionQueue queue;

    RtAwaitingAuthoritySectionQueue(int capacity) {
        queue = new RtReadySectionQueue(capacity);
    }

    boolean offer(long sectionKey) {
        return queue.offer(sectionKey);
    }

    long poll() {
        return queue.poll();
    }

    void clear() {
        queue.clear();
    }

    int size() {
        return queue.size();
    }

    int maximumSize() {
        return queue.maximumSize();
    }

    long offers() {
        return queue.offers();
    }

    long coalesced() {
        return queue.coalesced();
    }

    long polled() {
        return queue.polled();
    }

    long backpressure() {
        return queue.backpressure();
    }

    long boundedPrimitivePayloadBytes() {
        return (long) queue.capacity() * Long.BYTES;
    }
}
