package top.ceroxe.mcvulkanrt.integration.snapshot;

/** Point-in-time G5 health, performance and resource-debt evidence. */
public record RtSnapshotFactorySnapshot(
        long ownerThreadId,
        long attempts,
        long captured,
        long notReady,
        long backpressure,
        long stale,
        long invalidSource,
        long sourceFailures,
        long wrongThread,
        long closedAttempts,
        long released,
        long duplicateOrStaleReleases,
        long latencySamples,
        long p95DurationUpperBoundNanos,
        long maximumDurationNanos,
        long secondMaximumDurationNanos,
        int poolCapacity,
        int activeLeases,
        int maximumActiveLeases,
        long bytesPerSlot,
        long boundedPoolBytes,
        int traceCapacity,
        long boundedTraceBytes,
        long boundedTotalPayloadBytes,
        long traceSequence,
        long traceOverwritten,
        boolean closed,
        boolean gateFailed
) {
}
