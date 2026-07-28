package top.ceroxe.mcvulkanrt.integration.transientstate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded-rate G11 transient lifetime, scope, budget and failure export. */
public final class RtTransientStateReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G11 transient state audit";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G11");
    private static final long PERIOD_NANOS = 30_000_000_000L;
    private static long lastReportNanos;
    private static boolean publicationReported;
    private static boolean failureReported;

    private RtTransientStateReporter() {
    }

    public static void reportInstalled(RtTransientGateSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        publicationReported = snapshot != null && snapshot.framesPublished() != 0L;
        failureReported = snapshot != null && snapshot.gateFailed();
        report("installed", snapshot);
    }

    public static void reportAfterFrame(RtTransientGateSnapshot snapshot) {
        long now = System.nanoTime();
        if (snapshot != null && snapshot.gateFailed() && !failureReported) {
            failureReported = true;
            report("failure", snapshot);
        } else if (snapshot != null && snapshot.framesPublished() != 0L && !publicationReported) {
            publicationReported = true;
            report("first-published", snapshot);
        } else if (now - lastReportNanos >= PERIOD_NANOS) {
            report("periodic", snapshot);
        }
    }

    public static void reportFinal(RtTransientGateSnapshot snapshot) {
        report("client-stopping", snapshot);
    }

    private static void report(String phase, RtTransientGateSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        if (snapshot == null) {
            LOGGER.error("{} {}: verdict=FAIL, reason=missing-transient-owner", RUNTIME_MARKER, phase);
            return;
        }
        RtTransientStateJfrEvent.emit(phase, snapshot);
        LOGGER.info(
                "{} {}: verdict={}, semanticInput=BLOCKED_PAYLOAD_MAPPING, frames={}/{}/aborted:{}, skips=transitionPending:{}/inactive:{}, recorded={}, overflow={}, observedKindMask=0x{}, payloadKindMask=0x{}, payloadBytes=current:{}/total:{}, wrongThread={}, transition={}/{}, levelEpoch={}, levelActive={}, frameSequence={}, firstFailure={}/{}, frameOpen={}, closed={}",
                RUNTIME_MARKER, phase, verdict(snapshot), snapshot.framesStarted(),
                snapshot.framesPublished(), snapshot.framesAborted(),
                snapshot.transitionPendingSkips(), snapshot.inactiveLevelSkips(),
                snapshot.totalRecorded(), snapshot.totalOverflow(),
                Long.toUnsignedString(snapshot.observedKindMask(), 16),
                Long.toUnsignedString(snapshot.payloadKindMask(), 16),
                snapshot.currentPayloadBytes(), snapshot.totalPayloadBytes(),
                snapshot.wrongThreadAccesses(), snapshot.observedTransitionToken(),
                snapshot.appliedTransitionToken(), snapshot.levelEpoch(), snapshot.levelActive(),
                snapshot.frameSequence(), snapshot.firstFailureCode(), snapshot.firstFailureSite(), snapshot.frameOpen(),
                snapshot.closed()
        );
    }

    static String verdict(RtTransientGateSnapshot snapshot) {
        if (snapshot.gateFailed()) return "FAIL";
        if (snapshot.frameOpen()) return "DRAINING";
        if (snapshot.framesPublished() == 0L) return snapshot.closed() ? "HOST_ONLY" : "WAITING";
        return "COUNT_ONLY";
    }
}
