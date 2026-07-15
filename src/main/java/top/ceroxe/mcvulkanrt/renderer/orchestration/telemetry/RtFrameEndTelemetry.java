package top.ceroxe.mcvulkanrt.renderer.orchestration.telemetry;

import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtPresentationBridge;

import java.util.Objects;

/**
 * Owns frame-end measurements and their bounded logging admission.
 *
 * <p>The renderer drives the Minecraft lifecycle, but it must not also own
 * telemetry state. Keeping the timing window and both cadence gates together
 * guarantees that diagnostic policy cannot silently affect frame submission or
 * presentation ownership.</p>
 */
public final class RtFrameEndTelemetry {
    private final Timing timing = new Timing();
    private final FrameEndTimingLogGate frameEndLogGate;
    private final PipelineStatusLogGate pipelineStatusLogGate;

    public RtFrameEndTelemetry(long frameEndLogInterval, long pipelineLogInterval, long slowFrameLogInterval) {
        frameEndLogGate = new FrameEndTimingLogGate(frameEndLogInterval, slowFrameLogInterval);
        pipelineStatusLogGate = new PipelineStatusLogGate(pipelineLogInterval, slowFrameLogInterval);
    }

    public Timing timing() {
        return timing;
    }

    public FrameEndTimingLogGate frameEndLogGate() {
        return frameEndLogGate;
    }

    public PipelineStatusLogGate pipelineStatusLogGate() {
        return pipelineStatusLogGate;
    }

    /** Complete in-memory timing window for one renderer instance. */
    public static final class Timing {
        private final Stage total = new Stage("total");
        private final Stage telemetry = new Stage("telemetry");
        private final Stage drain = new Stage("drain");
        private final Stage acceptCore = new Stage("rtAccept");
        private final Stage remember = new Stage("remember");
        private final Stage logGate = new Stage("logGate");
        private final Stage backfill = new Stage("backfill");
        private final Stage diagnostics = new Stage("diagnostics");
        private long smokeWindowStartNanos;
        private long smokeLastSamples;
        private long smokeLastTotalMicros;
        private long smokeLastTelemetryMicros;
        private long smokeLastDrainMicros;
        private long smokeLastAcceptMicros;
        private long smokeLastRememberMicros;
        private long smokeLastLogGateMicros;
        private long smokeLastBackfillMicros;
        private long smokeLastDiagnosticsMicros;

        public Stage total() { return total; }
        public Stage telemetry() { return telemetry; }
        public Stage drain() { return drain; }
        public Stage acceptCore() { return acceptCore; }
        public Stage remember() { return remember; }
        public Stage logGate() { return logGate; }
        public Stage backfill() { return backfill; }
        public Stage diagnostics() { return diagnostics; }

        public FrameEndTimingSnapshot snapshot() {
            return new FrameEndTimingSnapshot(
                    total.snapshot(), telemetry.snapshot(), drain.snapshot(), acceptCore.snapshot(),
                    remember.snapshot(), logGate.snapshot(), backfill.snapshot(), diagnostics.snapshot()
            );
        }

        public void maybeLogSmokeWindow() {
            if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
                return;
            }
            long now = System.nanoTime();
            if (smokeWindowStartNanos == 0L) {
                smokeWindowStartNanos = now;
                rememberSmokeTotals();
                return;
            }
            if (now - smokeWindowStartNanos < 1_000_000_000L) {
                return;
            }
            RtTakeoverTimeline.logSmokeAggregate(
                    "rendererFrameEndStages",
                    "windowMs=" + (now - smokeWindowStartNanos) / 1_000_000L
                            + ", frames=" + Math.max(0L, total.samples - smokeLastSamples)
                            + ", totalMicros=" + delta(total.totalMicros, smokeLastTotalMicros)
                            + ", telemetryMicros=" + delta(telemetry.totalMicros, smokeLastTelemetryMicros)
                            + ", drainMicros=" + delta(drain.totalMicros, smokeLastDrainMicros)
                            + ", rtAcceptMicros=" + delta(acceptCore.totalMicros, smokeLastAcceptMicros)
                            + ", rememberMicros=" + delta(remember.totalMicros, smokeLastRememberMicros)
                            + ", logGateMicros=" + delta(logGate.totalMicros, smokeLastLogGateMicros)
                            + ", backfillMicros=" + delta(backfill.totalMicros, smokeLastBackfillMicros)
                            + ", diagnosticsMicros=" + delta(diagnostics.totalMicros, smokeLastDiagnosticsMicros)
            );
            smokeWindowStartNanos = now;
            rememberSmokeTotals();
        }

        private void rememberSmokeTotals() {
            smokeLastSamples = total.samples;
            smokeLastTotalMicros = total.totalMicros;
            smokeLastTelemetryMicros = telemetry.totalMicros;
            smokeLastDrainMicros = drain.totalMicros;
            smokeLastAcceptMicros = acceptCore.totalMicros;
            smokeLastRememberMicros = remember.totalMicros;
            smokeLastLogGateMicros = logGate.totalMicros;
            smokeLastBackfillMicros = backfill.totalMicros;
            smokeLastDiagnosticsMicros = diagnostics.totalMicros;
        }

        private static long delta(long current, long previous) {
            return Math.max(0L, current - previous);
        }
    }

    /** A single named stage; records micros to avoid frame-end floating point churn. */
    public static final class Stage {
        private final String name;
        private long samples;
        private long lastMicros;
        private long maxMicros;
        private long totalMicros;

        private Stage(String name) {
            this.name = Objects.requireNonNull(name, "name");
        }

        public void record(long elapsedNanos) {
            long micros = nanosToMicros(elapsedNanos);
            samples++;
            lastMicros = micros;
            maxMicros = Math.max(maxMicros, micros);
            totalMicros += micros;
        }

        private RtPresentationBridge.TimingSnapshot snapshot() {
            return new RtPresentationBridge.TimingSnapshot(
                    name, samples, lastMicros, maxMicros, samples == 0L ? 0L : totalMicros / samples
            );
        }

        private static long nanosToMicros(long nanos) {
            return nanos <= 0L ? 0L : Math.max(1L, (nanos + 999L) / 1_000L);
        }
    }
}
