package top.ceroxe.mcvulkanrt.integration.scene;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded-rate G8 transaction, latency and ownership export for smoke/JFR correlation. */
public final class RtSceneReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G8 scene transaction audit";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G8");
    private static final long PERIOD_NANOS = 30_000_000_000L;
    private static long lastReportNanos;
    private static boolean acceptanceReported;
    private static boolean failureReported;

    private RtSceneReporter() {
    }

    public static void reportInstalled(RtSceneGateSnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        acceptanceReported = snapshot != null && snapshot.acceptedSceneRevision() >= 0L;
        failureReported = false;
        report("installed", snapshot);
    }

    public static void reportAfterTick(RtSceneGateSnapshot snapshot) {
        if (snapshot == null) return;
        long now = System.nanoTime();
        if (snapshot.gateFailed() && !failureReported) {
            failureReported = true;
            report("failure", snapshot);
        } else if (!acceptanceReported && snapshot.acceptedSceneRevision() >= 0L) {
            acceptanceReported = true;
            report("first-accepted", snapshot);
        } else if (now - lastReportNanos >= PERIOD_NANOS) {
            report("periodic", snapshot);
        }
    }

    public static void reportFinal(RtSceneGateSnapshot snapshot) {
        report("client-stopping", snapshot);
    }

    private static void report(String phase, RtSceneGateSnapshot snapshot) {
        if (snapshot == null) {
            LOGGER.error("{} {}: verdict=FAIL, reason=missing-scene-owner", RUNTIME_MARKER, phase);
            return;
        }
        lastReportNanos = System.nanoTime();
        RtScenePipelineJfrEvent.emit(phase, snapshot);
        LOGGER.info(
                "{} {}: verdict={}, takeover={}, acceptedRevision={}, nextRevision={}, resourceGeneration={}, pendingResults={}/peak:{}, retirements={}/{}, prepared={}, inFlight={}, resetPending={}, transactions=built:{}/admitted:{}/accepted:{}/backpressure:{}/retryDeferredTicks:{}/retryBackoffNanos:{}/maxRetryBackoffNanos:{}/failures:{}, results=accepted:{}/released:{}/stale:{}/debt:{}, resets={}/{}, upserts=texture:{}/material:{}/mesh:{}/instance:{}, removals=mesh:{}/instance:{}, assembly=P95:{}/max:{}/secondMax:{}, applyExecution=P95:{}/max:{}/secondMax:{}, applyTiming=timed:{}/untimed:{}, applyQueue=P95:{}/max:{}/secondMax:{}, applyObservation=P95:{}/max:{}/secondMax:{}, applyWall=P95:{}/max:{}/secondMax:{}, lastFailure={}/{}, closed={}",
                RUNTIME_MARKER, phase, verdict(snapshot), snapshot.takeoverState(),
                snapshot.acceptedSceneRevision(), snapshot.nextSceneRevision(),
                snapshot.acceptedResourceGeneration(), snapshot.pendingResults(),
                snapshot.maximumPendingResults(), snapshot.pendingRetirements(),
                snapshot.acceptedRetirements(), snapshot.prepared(),
                snapshot.inFlight(), snapshot.resetPending(), snapshot.transactionsBuilt(),
                snapshot.transactionsAdmitted(), snapshot.transactionsAccepted(),
                snapshot.admissionBackpressure(), snapshot.retryDeferredTicks(),
                snapshot.currentRetryBackoffNanos(), snapshot.maximumRetryBackoffNanos(),
                snapshot.applyFailures(),
                snapshot.resultsAccepted(), snapshot.resultsReleased(), snapshot.staleResults(),
                snapshot.openResultLeases(), snapshot.resetsRequested(), snapshot.resetsAccepted(),
                snapshot.upsertedTextures(), snapshot.upsertedMaterials(), snapshot.upsertedMeshes(),
                snapshot.upsertedInstances(), snapshot.removedMeshes(), snapshot.removedInstances(),
                snapshot.assemblyP95Nanos(), snapshot.assemblyMaximumNanos(),
                snapshot.assemblySecondMaximumNanos(), snapshot.applyP95Nanos(),
                snapshot.applyMaximumNanos(), snapshot.applySecondMaximumNanos(),
                snapshot.timedApplyCompletions(), snapshot.untimedApplyCompletions(),
                snapshot.applyQueueP95Nanos(), snapshot.applyQueueMaximumNanos(),
                snapshot.applyQueueSecondMaximumNanos(), snapshot.applyObservationP95Nanos(),
                snapshot.applyObservationMaximumNanos(), snapshot.applyObservationSecondMaximumNanos(),
                snapshot.applyWallP95Nanos(), snapshot.applyWallMaximumNanos(),
                snapshot.applyWallSecondMaximumNanos(), snapshot.lastFailureCode(),
                snapshot.lastFailureType(), snapshot.closed()
        );
    }

    static String verdict(RtSceneGateSnapshot snapshot) {
        if (snapshot.gateFailed()) return "FAIL";
        if (snapshot.pendingResults() != 0 || snapshot.pendingRetirements() != 0
                || snapshot.prepared() || snapshot.inFlight() || snapshot.resetPending()) {
            return "DRAINING";
        }
        return snapshot.acceptedSceneRevision() >= 0L ? "PASS" : "HOST_ONLY";
    }
}
