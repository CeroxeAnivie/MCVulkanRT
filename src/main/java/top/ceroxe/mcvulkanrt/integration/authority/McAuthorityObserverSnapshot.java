package top.ceroxe.mcvulkanrt.integration.authority;

import java.util.Arrays;

/** Point-in-time G2 diagnostics; construction is never permitted on an observer hot path. */
public record McAuthorityObserverSnapshot(
        int capacity,
        int logicalEventBytes,
        int storedEventBytes,
        long reservedPrimitiveBytes,
        long acceptedEvents,
        long consumedEvents,
        long queueDepth,
        long drainPasses,
        long timedDrainPasses,
        long maximumObservedDepth,
        long maximumDrainBatch,
        long p95DrainNanos,
        long maximumDrainNanos,
        long secondMaximumDrainNanos,
        long overflowEvents,
        long sequenceViolations,
        long invalidTypeEvents,
        long producerThreadViolations,
        long consumerThreadViolations,
        long externalFailures,
        long consumerThreadId,
        long firstSequence,
        long nextExpectedSequence,
        long observedTypeMask,
        long[] countsByType,
        boolean gateFailed
) {
    public McAuthorityObserverSnapshot {
        countsByType = Arrays.copyOf(countsByType, countsByType.length);
    }

    @Override
    public long[] countsByType() {
        return Arrays.copyOf(countsByType, countsByType.length);
    }
}
