package top.ceroxe.mcvulkanrt.integration.environment;

/** Cold-path G11 health export; no Minecraft render-state object is retained. */
public record RtFrameEnvironmentGateSnapshot(
        long captureAttempts,
        long framesPublished,
        long transitionPendingSkips,
        long inactiveLevelSkips,
        long staleCommitSkips,
        long invalidCaptures,
        long incompleteCaptures,
        long duplicateComponents,
        long wrongThreadCaptures,
        long reentrantCaptures,
        long abortedCaptures,
        long snapshotRetries,
        long observedTransitionToken,
        long appliedTransitionToken,
        long levelEpoch,
        long publishedRevision,
        int latestComponentMask,
        long ownerThreadId,
        RtFrameEnvironmentFailureCode firstFailureCode,
        String firstFailureType,
        boolean levelActive,
        boolean captureOpen,
        boolean closed,
        boolean gateFailed
) {
}
