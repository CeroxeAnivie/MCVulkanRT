package top.ceroxe.mcvulkanrt.integration.snapshot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Controlled G5 text export; capture and worker hot paths only update primitive counters/ring data. */
public final class RtSnapshotReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G5 immutable snapshot factory";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G5");

    private RtSnapshotReporter() {
    }

    public static void reportInstalled(RtSnapshotFactorySnapshot snapshot) {
        if (snapshot == null) return;
        LOGGER.info(
                "{} installed: owner=single-client-thread, liveReads=synchronous-only, poolCapacity={}, bytesPerSlot={}, boundedPoolBytes={}, traceCapacity={}, boundedTraceBytes={}, boundedTotalPayloadBytes={}, backpressure=non-blocking, workerLiveMinecraftRefs=false",
                RUNTIME_MARKER,
                snapshot.poolCapacity(), snapshot.bytesPerSlot(), snapshot.boundedPoolBytes(),
                snapshot.traceCapacity(), snapshot.boundedTraceBytes(),
                snapshot.boundedTotalPayloadBytes()
        );
    }

    public static void reportFinal(RtSnapshotFactorySnapshot snapshot) {
        if (snapshot == null) return;
        String verdict = snapshot.gateFailed() ? "FAIL"
                : snapshot.activeLeases() == 0 ? "PASS" : "DRAINING";
        LOGGER.info(
                "{} client-stopping: verdict={}, closed={}, attempts={}, captured={}, notReady={}, backpressure={}, stale={}, invalidSource={}, sourceFailures={}, wrongThread={}, closedAttempts={}, releases={}, releaseFailures={}, leases={}/peak:{}, latencySamples={}, p95UpperBoundNanos={}, maxNanos={}, secondMaxNanos={}, poolBytes={}, traceBytes={}, totalPayloadBytes={}, trace={}/capacity:{}/overwritten:{}",
                RUNTIME_MARKER,
                verdict, snapshot.closed(), snapshot.attempts(), snapshot.captured(),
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
