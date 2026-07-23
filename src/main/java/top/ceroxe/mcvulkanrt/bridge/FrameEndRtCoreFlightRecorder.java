package top.ceroxe.mcvulkanrt.bridge;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/**
 * Captures the only three calls inside the frame-end RT bridge when that bridge is slow.
 *
 * <p>The event is deliberately thresholded and disabled outside causality smoke runs. It makes
 * the host bridge and native accept-frame transaction independently attributable without adding
 * a rendering branch or retaining frame state.</p>
 */
final class FrameEndRtCoreFlightRecorder {
    private static final boolean ENABLED = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
    private static final long STALL_THRESHOLD_NANOS = 8_000_000L;
    private static final EventType EVENT_TYPE = eventType();

    private FrameEndRtCoreFlightRecorder() {
    }

    static void record(long frameSequence, long publishNanos, long observeNanos, long smokeNanos) {
        long totalNanos = Math.max(0L, publishNanos) + Math.max(0L, observeNanos) + Math.max(0L, smokeNanos);
        if (!ENABLED || EVENT_TYPE == null || totalNanos < STALL_THRESHOLD_NANOS || !EVENT_TYPE.isEnabled()) {
            return;
        }
        try {
            FrameEndRtCoreEvent event = new FrameEndRtCoreEvent();
            event.frameSequence = frameSequence;
            event.totalMicros = totalNanos / 1_000L;
            event.publishCurrentMicros = Math.max(0L, publishNanos) / 1_000L;
            event.observedFrameEndMicros = Math.max(0L, observeNanos) / 1_000L;
            event.smokeProbeMicros = Math.max(0L, smokeNanos) / 1_000L;
            event.commit();
        } catch (RuntimeException | LinkageError ignored) {
            // Diagnostics must never disturb the game render path.
        }
    }

    private static EventType eventType() {
        if (!ENABLED) {
            return null;
        }
        try {
            return EventType.getEventType(FrameEndRtCoreEvent.class);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    @Name("top.ceroxe.mcvulkanrt.FrameEndRtCore")
    @Label("MCVulkanRT Frame-end RT Core")
    @Category({"MCVulkanRT", "Frame", "RT Core"})
    @StackTrace(false)
    static final class FrameEndRtCoreEvent extends Event {
        @Label("Frame sequence") long frameSequence;
        @Label("Total us") long totalMicros;
        @Label("Publish current us") long publishCurrentMicros;
        @Label("Observed frame-end us") long observedFrameEndMicros;
        @Label("Smoke probe us") long smokeProbeMicros;
    }
}
