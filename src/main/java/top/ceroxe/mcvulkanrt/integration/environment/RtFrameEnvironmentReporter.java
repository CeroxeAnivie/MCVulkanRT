package top.ceroxe.mcvulkanrt.integration.environment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded-rate G11 lifetime, atomicity, and failure export. */
public final class RtFrameEnvironmentReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G11 frame environment audit";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G11");
    private static final long PERIOD_NANOS = 30_000_000_000L;
    private static long lastReportNanos;
    private static boolean publicationReported;
    private static boolean failureReported;

    private RtFrameEnvironmentReporter() {
    }

    public static void reportInstalled(RtFrameEnvironmentGateSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        publicationReported = snapshot != null && snapshot.framesPublished() != 0L;
        failureReported = snapshot != null && snapshot.gateFailed();
        report("installed", snapshot);
    }

    public static void reportAfterCapture(RtFrameEnvironmentOwner owner) {
        long now = System.nanoTime();
        if (owner.hasFailed() && !failureReported) {
            failureReported = true;
            report("failure", owner.gateSnapshot());
        } else if (owner.hasPublishedFrame() && !publicationReported) {
            publicationReported = true;
            report("first-published", owner.gateSnapshot());
        } else if (now - lastReportNanos >= PERIOD_NANOS) {
            report("periodic", owner.gateSnapshot());
        }
    }

    public static void reportFinal(RtFrameEnvironmentGateSnapshot snapshot) {
        report("client-stopping", snapshot);
    }

    private static void report(String phase, RtFrameEnvironmentGateSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        if (snapshot == null) {
            LOGGER.error("{} {}: verdict=FAIL, reason=missing-environment-owner", RUNTIME_MARKER, phase);
            return;
        }
        RtFrameEnvironmentJfrEvent.emit(phase, snapshot);
        LOGGER.info(
                "{} {}: verdict={}, captures={}, published={}, skips=transitionPending:{}/inactive:{}/staleCommit:{}, rejected=invalid:{}/incomplete:{}/duplicate:{}/wrongThread:{}/reentrant:{}/aborted:{}, snapshotRetries={}, transition=observed:{}/applied:{}, levelEpoch={}, levelActive={}, publishedRevision={}, componentMask=0x{}, ownerThread={}, logicalPrimitiveBytes={}, firstFailure={}/{}, captureOpen={}, closed={}",
                RUNTIME_MARKER, phase, verdict(snapshot), snapshot.captureAttempts(),
                snapshot.framesPublished(), snapshot.transitionPendingSkips(),
                snapshot.inactiveLevelSkips(), snapshot.staleCommitSkips(),
                snapshot.invalidCaptures(), snapshot.incompleteCaptures(),
                snapshot.duplicateComponents(), snapshot.wrongThreadCaptures(),
                snapshot.reentrantCaptures(), snapshot.abortedCaptures(),
                snapshot.snapshotRetries(), snapshot.observedTransitionToken(),
                snapshot.appliedTransitionToken(), snapshot.levelEpoch(), snapshot.levelActive(),
                snapshot.publishedRevision(),
                Integer.toUnsignedString(snapshot.latestComponentMask(), 16),
                snapshot.ownerThreadId(), RtFrameEnvironmentOwner.LOGICAL_PRIMITIVE_BYTES,
                snapshot.firstFailureCode(), snapshot.firstFailureType(),
                snapshot.captureOpen(), snapshot.closed()
        );
    }

    static String verdict(RtFrameEnvironmentGateSnapshot snapshot) {
        if (snapshot.gateFailed()) return "FAIL";
        if (snapshot.captureOpen()) return "DRAINING";
        if (snapshot.framesPublished() == 0L) return snapshot.closed() ? "HOST_ONLY" : "WAITING";
        return "PASS";
    }
}
