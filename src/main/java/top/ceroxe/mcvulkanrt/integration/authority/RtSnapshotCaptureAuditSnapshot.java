package top.ceroxe.mcvulkanrt.integration.authority;

/** Immutable G5-only evidence for real Minecraft ready-to-snapshot handoff. */
public record RtSnapshotCaptureAuditSnapshot(
        int targetCaptures,
        long readyHints,
        long duplicateHints,
        long emptySections,
        long preflightNotReady,
        long preflightBlocked,
        long captureAttempts,
        long captured,
        long captureNotReady,
        long captureBackpressure,
        long captureStale,
        long invalidSource,
        long sourceFailures,
        long wrongThread,
        long closedAttempts,
        long contentChecksum,
        boolean targetReached,
        boolean gateFailed
) {
}
