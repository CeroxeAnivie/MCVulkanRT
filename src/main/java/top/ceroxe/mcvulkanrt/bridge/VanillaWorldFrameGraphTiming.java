package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;

/** Render-thread owner for the exact vanilla world-frame-graph timing window. */
final class VanillaWorldFrameGraphTiming {
    private long startedNanos;
    private long windowStartNanos;
    private long calls;
    private long totalNanos;
    private long maxNanos;

    void begin() {
        if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            startedNanos = System.nanoTime();
        }
    }

    void end() {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) return;
        long started = startedNanos;
        startedNanos = 0L;
        if (started == 0L) return;

        long now = System.nanoTime();
        long elapsed = Math.max(0L, now - started);
        if (windowStartNanos == 0L) windowStartNanos = now;
        calls++;
        totalNanos += elapsed;
        maxNanos = Math.max(maxNanos, elapsed);
        if (now - windowStartNanos < 1_000_000_000L) return;

        RtTakeoverTimeline.logSmokeAggregate(
                "vanillaWorldFrameGraph",
                "windowMs=" + (now - windowStartNanos) / 1_000_000L
                        + ", calls=" + calls
                        + ", totalMicros=" + totalNanos / 1_000L
                        + ", avgMicros=" + totalNanos / Math.max(1L, calls) / 1_000L
                        + ", maxMicros=" + maxNanos / 1_000L
        );
        windowStartNanos = now;
        calls = 0L;
        totalNanos = 0L;
        maxNanos = 0L;
    }

    void reset() {
        startedNanos = 0L;
        windowStartNanos = 0L;
        calls = 0L;
        totalNanos = 0L;
        maxNanos = 0L;
    }
}
