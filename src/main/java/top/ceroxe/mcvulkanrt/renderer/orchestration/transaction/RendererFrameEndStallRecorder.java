package top.ceroxe.mcvulkanrt.renderer.orchestration.transaction;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/**
 * Attributes a slow frame-end transaction to one fixed coordinator phase.
 *
 * <p>This recorder is smoke-only and observes already completed work. It deliberately has no
 * reference to renderer state, so diagnostics cannot extend scene ownership or alter scheduling.</p>
 */
final class RendererFrameEndStallRecorder {
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final long THRESHOLD_NANOS = 8_000_000L;
    private static final EventType EVENT_TYPE = eventType();

    private RendererFrameEndStallRecorder() {
    }

    static void record(
            long totalNanos,
            long telemetryNanos,
            long capabilityNanos,
            long drainNanos,
            long submitNanos,
            long rememberNanos,
            long logGateNanos,
            long backfillNanos,
            long diagnosticsNanos
    ) {
        if (!ENABLED || EVENT_TYPE == null || totalNanos < THRESHOLD_NANOS || !EVENT_TYPE.isEnabled()) {
            return;
        }
        try {
            RendererFrameEndStallEvent event = new RendererFrameEndStallEvent();
            event.totalMicros = micros(totalNanos);
            event.telemetryMicros = micros(telemetryNanos);
            event.capabilityMicros = micros(capabilityNanos);
            event.drainMicros = micros(drainNanos);
            event.submitMicros = micros(submitNanos);
            event.rememberMicros = micros(rememberNanos);
            event.logGateMicros = micros(logGateNanos);
            event.backfillMicros = micros(backfillNanos);
            event.diagnosticsMicros = micros(diagnosticsNanos);
            event.commit();
        } catch (RuntimeException | LinkageError ignored) {
            // JFR must never become a renderer failure path.
        }
    }

    private static long micros(long nanos) {
        return Math.max(0L, nanos) / 1_000L;
    }

    private static EventType eventType() {
        if (!ENABLED) return null;
        try {
            return EventType.getEventType(RendererFrameEndStallEvent.class);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.RendererFrameEndStall")
    @Label("MCVulkanRT Renderer Frame-end Stall")
    @Category({"MCVulkanRT", "Frame", "Frame End"})
    @StackTrace(false)
    static final class RendererFrameEndStallEvent extends Event {
        @Label("Total us") long totalMicros;
        @Label("Telemetry us") long telemetryMicros;
        @Label("Capability us") long capabilityMicros;
        @Label("Drain us") long drainMicros;
        @Label("Submit us") long submitMicros;
        @Label("Remember us") long rememberMicros;
        @Label("Log gate us") long logGateMicros;
        @Label("Backfill us") long backfillMicros;
        @Label("Diagnostics us") long diagnosticsMicros;
    }
}
