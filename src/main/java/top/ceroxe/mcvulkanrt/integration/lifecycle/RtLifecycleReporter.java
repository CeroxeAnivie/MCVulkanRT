package top.ceroxe.mcvulkanrt.integration.lifecycle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Cold-path, structured lifecycle evidence for mechanical smoke assertions.
 *
 * <p>The reporter is intentionally called only at terminal state transitions. It never runs from
 * the per-command trace path, and logging failure cannot change renderer ownership state.</p>
 */
final class RtLifecycleReporter {
    private static final Logger LOGGER = LoggerFactory.getLogger(RtLifecycleReporter.class);
    private static final String PREFIX = "MCVulkanRT G1 renderer lifecycle";

    private final AtomicReference<RtLifecycleState> lastReported = new AtomicReference<>();
    private final Consumer<String> sink;

    RtLifecycleReporter() {
        this(LOGGER::info);
    }

    RtLifecycleReporter(Consumer<String> sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    void report(RtLifecycleSnapshot snapshot) {
        RtLifecycleState state = snapshot.state();
        if (state != RtLifecycleState.READY
                && state != RtLifecycleState.FAILED
                && state != RtLifecycleState.CLOSED) {
            return;
        }
        if (lastReported.getAndSet(state) == state) {
            return;
        }
        String message = PREFIX
                + " epoch=" + snapshot.rendererEpoch()
                + " state=" + state
                + " provider=" + snapshot.providerStatus()
                + " failureCode=" + snapshot.activeFailure().code()
                + " queue=" + snapshot.queueDepth() + "/" + snapshot.queueCapacity()
                + " inFlight=" + snapshot.inFlight()
                + " lease=" + snapshot.outstandingGpuFrameLeases()
                + " nativeCleanup=" + snapshot.nativeCleanupPending()
                + " recovery=" + snapshot.deviceRecoveryPending()
                + " interop=" + snapshot.vulkanInteropAvailable()
                + " worker=" + snapshot.workerAlive()
                + " cleanup=" + snapshot.cleanupComplete()
                + " traceOverwritten=" + snapshot.traceOverwritten()
                + " traceDropped=" + snapshot.traceDropped();
        try {
            sink.accept(message);
        } catch (RuntimeException ignored) {
            // Diagnostics must never become a lifecycle failure.
        }
    }
}
