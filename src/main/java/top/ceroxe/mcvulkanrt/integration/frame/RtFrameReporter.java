package top.ceroxe.mcvulkanrt.integration.frame;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded-rate G9 admission, causality and lease-ownership export. */
public final class RtFrameReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G9 frame admission audit";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G9");
    private static final long PERIOD_NANOS = 30_000_000_000L;
    private static long lastReportNanos;
    private static boolean scheduledReported;
    private static boolean failureReported;

    private RtFrameReporter() {
    }

    public static void reportInstalled(RtFrameGateSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        report("installed", snapshot);
    }

    static void reportAfterCapture(RtFrameCoordinator coordinator) {
        long now = System.nanoTime();
        if (coordinator.hasFailed() && !failureReported) {
            failureReported = true;
            report("failure", coordinator.snapshot());
        } else if (coordinator.hasScheduledFrame() && !scheduledReported) {
            scheduledReported = true;
            report("first-scheduled", coordinator.snapshot());
        } else if (now - lastReportNanos >= PERIOD_NANOS) {
            report("periodic", coordinator.snapshot());
        }
    }

    public static void reportFinal(RtFrameGateSnapshot snapshot) {
        report("client-stopping", snapshot);
    }

    private static void report(String phase, RtFrameGateSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        if (snapshot == null) {
            LOGGER.error("{} {}: verdict=FAIL, reason=missing-frame-owner", RUNTIME_MARKER, phase);
            return;
        }
        String verdict = snapshot.gateFailed() || !snapshot.stagedCapturesConserved() ? "FAIL"
                : snapshot.closed() && snapshot.scheduledDebt() == 0 && !snapshot.pollInFlight()
                ? "PASS" : snapshot.framesScheduled() == 0 ? "WAITING" : "ACTIVE";
        LOGGER.info(
                "{} {}: verdict={}, capture=staged:{}/committed:{}/aborted:{}/debt:{}/projectionBlocked:{}/lastProjectionBlocker:{}, dynamicEnvironment=staged:{}:{}/accepted:{}:{}/lag:{}/owned:{}:{}, handoff=buffered:{}/peak:{}/hits:{}/misses:{}/evictions:{}, requests={}, admitted={}, scheduled={}, deferred={}, admissionBackpressure={}, ledgerBackpressure={}, semanticBlockedSkips={}, semanticCancelledPrepared={}, replacementWarmupSkips={}, dynamicHandoffSkips={}, readinessCancelledPrepared={}, polls={}/notReady:{}, completedLeases={}, leasesClosed={}, leasesTransferred={}, superseded={}, shutdownTransfer=scheduled:{}/commands:{}, debt={}/peak:{}, prepared={}, submitInFlight={}, pollInFlight={}, scheduledSequence/revision={}/{}, completedSequence/revision/resource={}/{}/{}, submit=P95:{}/max:{}/secondMax:{}, poll=P95:{}/max:{}/secondMax:{}, lastFailure={}/{}/{}, closed={}",
                RUNTIME_MARKER, phase, verdict, snapshot.capturesStaged(),
                snapshot.capturesCommitted(), snapshot.capturesAborted(), snapshot.stagedCaptureDebt(),
                snapshot.projectionBlockedFrames(), snapshot.lastProjectionBlocker(),
                snapshot.latestStagedEnvironmentLevelEpoch(),
                snapshot.latestStagedEnvironmentRevision(),
                snapshot.acceptedDynamicEnvironmentLevelEpoch(),
                snapshot.acceptedDynamicEnvironmentRevision(),
                snapshot.dynamicEnvironmentRevisionLag(),
                snapshot.lastOwnedEnvironmentLevelEpoch(),
                snapshot.lastOwnedEnvironmentRevision(),
                snapshot.handoffBufferedFrames(), snapshot.maximumHandoffBufferedFrames(),
                snapshot.handoffFrameHits(), snapshot.handoffFrameMisses(),
                snapshot.handoffFrameEvictions(),
                snapshot.requestsBuilt(),
                snapshot.submissionsAdmitted(), snapshot.framesScheduled(),
                snapshot.providerDeferred(), snapshot.admissionBackpressure(),
                snapshot.ledgerBackpressure(), snapshot.semanticBlockedSkips(),
                snapshot.preparedRequestsCancelledForSemanticBlock(),
                snapshot.replacementWarmupSkips(),
                snapshot.dynamicHandoffSkips(),
                snapshot.preparedRequestsCancelledForReadinessBlock(),
                snapshot.pollCommands(), snapshot.pollNotReady(),
                snapshot.completedLeases(), snapshot.leasesClosed(), snapshot.leasesTransferred(),
                snapshot.supersededFrames(),
                snapshot.shutdownTransferredScheduledFrames(), snapshot.shutdownTransferredCommands(),
                snapshot.scheduledDebt(), snapshot.maximumScheduledDebt(),
                snapshot.preparedRequest(), snapshot.submitInFlight(), snapshot.pollInFlight(),
                snapshot.lastScheduledSequence(), snapshot.lastScheduledSceneRevision(),
                snapshot.lastCompletedSequence(), snapshot.lastRenderedSceneRevision(),
                snapshot.lastResourceId(), snapshot.submitP95Nanos(),
                snapshot.submitMaximumNanos(), snapshot.submitSecondMaximumNanos(),
                snapshot.pollP95Nanos(), snapshot.pollMaximumNanos(),
                snapshot.pollSecondMaximumNanos(), snapshot.lastFailureCode(), snapshot.lastFailureType(),
                snapshot.lastFailureMessage(),
                snapshot.closed()
        );
    }
}
