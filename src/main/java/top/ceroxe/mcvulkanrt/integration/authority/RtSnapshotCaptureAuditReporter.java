package top.ceroxe.mcvulkanrt.integration.authority;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactorySnapshot;

/** Low-frequency G5 live-chain evidence; the capture hot path itself never formats text. */
final class RtSnapshotCaptureAuditReporter {
    static final String RUNTIME_MARKER = "MCVulkanRT G5 live snapshot audit";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G5Audit");
    private static final long PERIODIC_NANOS = 30_000_000_000L;
    private static long lastReportNanos;
    private static boolean completionReported;
    private static boolean failureReported;

    private RtSnapshotCaptureAuditReporter() {
    }

    static void reportInstalled(RtSnapshotCaptureAuditSnapshot snapshot) {
        if (snapshot == null) return;
        lastReportNanos = System.nanoTime();
        completionReported = false;
        failureReported = false;
        LOGGER.info(
                "{} installed: targetCaptures={}, maxReadyScansPerTick=64, maxFullCapturesPerTick=1, retainedSampleKeys={}, downstreamCompilerInstalled=false",
                RUNTIME_MARKER, snapshot.targetCaptures(), snapshot.targetCaptures()
        );
    }

    static void reportAfterTick(
            RtSnapshotCaptureAuditSnapshot audit,
            RtSnapshotFactorySnapshot factory
    ) {
        if (audit == null || factory == null) return;
        long now = System.nanoTime();
        if ((audit.gateFailed() || factory.gateFailed()) && !failureReported) {
            failureReported = true;
            report("failure", audit, factory);
        } else if (audit.targetReached() && !completionReported) {
            completionReported = true;
            report("target-reached", audit, factory);
        } else if (audit.readyHints() != 0L && now - lastReportNanos >= PERIODIC_NANOS) {
            report("periodic", audit, factory);
        }
    }

    static void reportFinal(
            RtSnapshotCaptureAuditSnapshot audit,
            RtSnapshotFactorySnapshot factory
    ) {
        if (audit != null && factory != null) report("client-stopping", audit, factory);
    }

    private static void report(
            String phase,
            RtSnapshotCaptureAuditSnapshot audit,
            RtSnapshotFactorySnapshot factory
    ) {
        lastReportNanos = System.nanoTime();
        boolean failed = audit.gateFailed() || factory.gateFailed();
        boolean closedCleanly = !factory.closed() || factory.activeLeases() == 0;
        String verdict = failed ? "FAIL"
                : audit.targetReached() && factory.activeLeases() == 0 ? "PASS" : "DRAINING";
        LOGGER.info(
                "{} {}: verdict={}, target={}/{}, readyHints={}/duplicates:{}, preflight=empty:{}/notReady:{}/blocked:{}, capture=attempts:{}/captured:{}/notReady:{}/backpressure:{}/stale:{}, failures=invalid:{}/source:{}/wrongThread:{}/closed:{}, leases=active:{}/released:{}/releaseFailures:{}, factoryLatency=samples:{}/p95UpperBoundNanos:{}/maxNanos:{}/secondMaxNanos:{}, checksum={}, factoryClosed={}, closedCleanly={}",
                RUNTIME_MARKER, phase, verdict, audit.captured(), audit.targetCaptures(),
                audit.readyHints(), audit.duplicateHints(), audit.emptySections(),
                audit.preflightNotReady(), audit.preflightBlocked(), audit.captureAttempts(),
                audit.captured(), audit.captureNotReady(), audit.captureBackpressure(),
                audit.captureStale(), audit.invalidSource(), audit.sourceFailures(),
                audit.wrongThread(), audit.closedAttempts(), factory.activeLeases(),
                factory.released(), factory.duplicateOrStaleReleases(),
                factory.latencySamples(), factory.p95DurationUpperBoundNanos(),
                factory.maximumDurationNanos(), factory.secondMaximumDurationNanos(),
                Long.toUnsignedString(audit.contentChecksum(), 16), factory.closed(), closedCleanly
        );
    }
}
