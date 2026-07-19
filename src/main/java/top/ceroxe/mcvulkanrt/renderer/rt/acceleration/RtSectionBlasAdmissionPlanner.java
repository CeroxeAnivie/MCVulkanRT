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
