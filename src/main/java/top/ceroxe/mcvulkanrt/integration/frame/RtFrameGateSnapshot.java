package top.ceroxe.mcvulkanrt.integration.frame;

import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;

/** Immutable G9 causality, backpressure, completion and ownership evidence. */
public record RtFrameGateSnapshot(
        long nextFrameSequence,
        long requestsBuilt,
        long submissionsAdmitted,
        long framesScheduled,
        long providerDeferred,
        long admissionBackpressure,
        long ledgerBackpressure,
        long semanticBlockedSkips,
        long preparedRequestsCancelledForSemanticBlock,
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
    }
}
