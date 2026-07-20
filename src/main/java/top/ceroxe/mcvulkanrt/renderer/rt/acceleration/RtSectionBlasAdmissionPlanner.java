package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

/** Pure capacity policy for foreground-reserved asynchronous section BLAS work. */
final class RtSectionBlasAdmissionPlanner {
    private static final int BACKGROUND_CAPACITY_DIVISOR = 4;

    private RtSectionBlasAdmissionPlanner() {
    }

    static int backgroundCapacity(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        return Math.max(1, capacity / BACKGROUND_CAPACITY_DIVISOR);
    }

    static int remainingBackgroundCapacity(int capacity, int retained) {
        if (retained < 0) {
            throw new IllegalArgumentException("retained must not be negative");
        }
        return Math.max(0, backgroundCapacity(capacity) - retained);
    }

    static int effectiveSubmissionWindow(int configuredCapacity, int orderedQueueCount) {
        if (configuredCapacity <= 0) {
            throw new IllegalArgumentException("configuredCapacity must be positive");
        }
        if (orderedQueueCount <= 0) {
            throw new IllegalArgumentException("orderedQueueCount must be positive");
        }
        return configuredCapacity;
    }

    /**
     * Maximum number of section-BLAS pages submitted but not yet completed on the ordered queue.
     *
     * <p>A Vulkan queue is FIFO and submitted work cannot be reprioritized. Keeping twelve CPU
     * recording transactions is useful, but submitting all twelve to one native queue turns a
     * later block mutation into seconds of non-preemptible queue wait. One page per ordered queue
     * keeps the device fed while leaving the next submission boundary available to newer
     * interactive work. CPU recording remains independently pipelined by
     * {@link #effectiveSubmissionWindow(int, int)}.</p>
     */
    static int gpuSubmissionWindow(int orderedQueueCount) {
        if (orderedQueueCount <= 0) {
            throw new IllegalArgumentException("orderedQueueCount must be positive");
        }
        return orderedQueueCount;
    }

    static int backgroundBatchCapacity(int capacity) {
        return Math.min(2, backgroundCapacity(capacity));
    }

    static long backgroundCapacity(long capacity) {
        if (capacity <= 0L) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        return Math.max(1L, capacity / BACKGROUND_CAPACITY_DIVISOR);
    }

    static long remainingBackgroundCapacity(long capacity, long retained) {
        if (retained < 0L) {
            throw new IllegalArgumentException("retained must not be negative");
        }
        return Math.max(0L, backgroundCapacity(capacity) - retained);
    }
}
