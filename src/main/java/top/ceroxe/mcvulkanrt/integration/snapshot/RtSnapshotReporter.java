package top.ceroxe.mcvulkanrt.integration.snapshot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Controlled G5 text export; capture and worker hot paths only update primitive counters/ring data. */
public final class RtSnapshotReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G5 immutable snapshot factory";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G5");
    private static final long PERIODIC_NANOS = 30_000_000_000L;
    private static long lastReportNanos;
    private static long lastReportedCaptured;
    private static boolean failureReported;
    private static boolean targetReported;

    private RtSnapshotReporter() {
    }

    public static void reportInstalled(RtSnapshotFactorySnapshot snapshot) {
        if (snapshot == null) return;
        lastReportNanos = System.nanoTime();
        lastReportedCaptured = 0L;
        failureReported = false;
        targetReported = false;
        LOGGER.info(
                "{} installed: owner=single-client-thread, liveReads=synchronous-only, poolCapacity={}, bytesPerSlot={}, boundedPoolBytes={}, traceCapacity={}, boundedTraceBytes={}, boundedTotalPayloadBytes={}, backpressure=non-blocking, workerLiveMinecraftRefs=false",
                RUNTIME_MARKER,
                snapshot.poolCapacity(), snapshot.bytesPerSlot(), snapshot.boundedPoolBytes(),
                snapshot.traceCapacity(), snapshot.boundedTraceBytes(),
                snapshot.boundedTotalPayloadBytes()
        );
    }

    /** Bounded-rate export for forced smoke termination, which may never run client stopping. */
    public static void reportAfterTick(
            RtSnapshotFactorySnapshot snapshot,
            boolean isolatedCaptureTargetReached
    ) {
        if (snapshot == null || snapshot.attempts() == 0L) return;
        long now = System.nanoTime();
        boolean firstCapture = lastReportedCaptured == 0L && snapshot.captured() != 0L;
        if (snapshot.gateFailed() && !failureReported) {
            failureReported = true;
            report("failure", snapshot);
        } else if (isolatedCaptureTargetReached && !targetReported) {
            // The first-capture sample is intentionally early and can be a cold outlier. Export
            // the completed isolated run once so smoke evidence reflects all captured snapshots.
            targetReported = true;
            report("target-reached", snapshot);
        } else if (firstCapture || now - lastReportNanos >= PERIODIC_NANOS) {
            report(firstCapture ? "first-capture" : "periodic", snapshot);
        }
    }

    public static void reportFinal(RtSnapshotFactorySnapshot snapshot) {
        if (snapshot != null) report("client-stopping", snapshot);
    }

    private static void report(String phase, RtSnapshotFactorySnapshot snapshot) {
        lastReportNanos = System.nanoTime();
        lastReportedCaptured = snapshot.captured();
        String verdict = snapshot.gateFailed() ? "FAIL"
                : snapshot.activeLeases() == 0 ? "PASS" : "DRAINING";
        LOGGER.info(
                "{} {}: verdict={}, closed={}, attempts={}, captured={}, notReady={}, backpressure={}, stale={}, invalidSource={}, sourceFailures={}, wrongThread={}, closedAttempts={}, releases={}, releaseFailures={}, leases={}/peak:{}, latencySamples={}, p95UpperBoundNanos={}, maxNanos={}, secondMaxNanos={}, poolBytes={}, traceBytes={}, totalPayloadBytes={}, trace={}/capacity:{}/overwritten:{}",
                RUNTIME_MARKER,
                phase, verdict, snapshot.closed(), snapshot.attempts(), snapshot.captured(),
                snapshot.notReady(), snapshot.backpressure(), snapshot.stale(), snapshot.invalidSource(),
                snapshot.sourceFailures(), snapshot.wrongThread(), snapshot.closedAttempts(),
                snapshot.released(), snapshot.duplicateOrStaleReleases(),
                snapshot.activeLeases(), snapshot.maximumActiveLeases(), snapshot.latencySamples(),
                snapshot.p95DurationUpperBoundNanos(), snapshot.maximumDurationNanos(),
                snapshot.secondMaximumDurationNanos(), snapshot.boundedPoolBytes(),
                snapshot.boundedTraceBytes(), snapshot.boundedTotalPayloadBytes(),
                snapshot.traceSequence(), snapshot.traceCapacity(), snapshot.traceOverwritten()
        );
    }
}
