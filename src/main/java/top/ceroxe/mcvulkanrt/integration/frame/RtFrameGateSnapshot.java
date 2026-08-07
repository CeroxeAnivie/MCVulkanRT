package top.ceroxe.mcvulkanrt.integration.frame;

import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;

/** Immutable G9 causality, backpressure, completion and ownership evidence. */
public record RtFrameGateSnapshot(
        long nextFrameSequence,
        long capturesStaged,
        long capturesCommitted,
        long capturesAborted,
        long projectionBlockedFrames,
        String lastProjectionBlocker,
        long requestsBuilt,
        long submissionsAdmitted,
        long framesScheduled,
        long providerDeferred,
        long admissionBackpressure,
        long ledgerBackpressure,
        long semanticBlockedSkips,
        long preparedRequestsCancelledForSemanticBlock,
        long replacementWarmupSkips,
        long dynamicHandoffSkips,
        long preparedRequestsCancelledForReadinessBlock,
        long pollCommands,
        long pollNotReady,
        long completedLeases,
        long leasesClosed,
        long leasesTransferred,
        long supersededFrames,
        long shutdownTransferredScheduledFrames,
        long shutdownTransferredCommands,
        int scheduledDebt,
        int maximumScheduledDebt,
        boolean preparedRequest,
        boolean submitInFlight,
        boolean pollInFlight,
        long lastScheduledSequence,
        long lastScheduledSceneRevision,
        long lastCompletedSequence,
        long lastRenderedSceneRevision,
        long lastResourceId,
        long latestStagedEnvironmentLevelEpoch,
        long latestStagedEnvironmentRevision,
        long acceptedDynamicEnvironmentLevelEpoch,
        long acceptedDynamicEnvironmentRevision,
        long dynamicEnvironmentRevisionLag,
        int handoffBufferedFrames,
        int maximumHandoffBufferedFrames,
        long handoffFrameHits,
        long handoffFrameMisses,
        long handoffFrameEvictions,
        long lastOwnedEnvironmentLevelEpoch,
        long lastOwnedEnvironmentRevision,
        long submitP95Nanos,
        long submitMaximumNanos,
        long submitSecondMaximumNanos,
        long pollP95Nanos,
        long pollMaximumNanos,
        long pollSecondMaximumNanos,
        RtLifecycleFailureCode lastFailureCode,
        String lastFailureType,
        String lastFailureMessage,
        boolean closed,
        boolean gateFailed
) {
    public RtFrameGateSnapshot {
        java.util.Objects.requireNonNull(lastFailureCode, "lastFailureCode");
        java.util.Objects.requireNonNull(lastFailureType, "lastFailureType");
        java.util.Objects.requireNonNull(lastFailureMessage, "lastFailureMessage");
        java.util.Objects.requireNonNull(lastProjectionBlocker, "lastProjectionBlocker");
    }

    /** A healthy runtime owns at most one open camera half-frame while the client is running. */
    public long stagedCaptureDebt() {
        return capturesStaged - capturesCommitted - capturesAborted;
    }

    public boolean stagedCapturesConserved() {
        long debt = stagedCaptureDebt();
        return debt >= 0L && debt <= (closed ? 0L : 1L);
    }
}
