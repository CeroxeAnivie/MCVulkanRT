package top.ceroxe.mcvulkanrt;

import java.util.Arrays;

/** A bounded render-thread window of actual completed-frame intervals. */
public final class FrameTimings {
    private static final long[] intervals = new long[240];
    private static final long[] sorted = new long[240];
    private static int size, cursor;
    private static long previous, sampledAt;
    private static Snapshot current = new Snapshot(0, 0, 0, 0);
    public record Snapshot(double fps, double p95Ms, double maxMs, int over50ms) {}
    private FrameTimings() {}

    public static void completed() {
        long now = System.nanoTime();
        if (previous != 0) {
            intervals[cursor] = now - previous;
            cursor = (cursor + 1) % intervals.length;
            size = Math.min(size + 1, intervals.length);
        }
        previous = now;
        if (size == 0 || now - sampledAt < 500_000_000L) return;
        long total = 0;
        int spikes = 0;
        for (int i = 0; i < size; i++) {
            sorted[i] = intervals[i]; total += intervals[i];
            if (intervals[i] > 50_000_000L) spikes++;
        }
        Arrays.sort(sorted, 0, size);
        current = new Snapshot(size * 1e9 / Math.max(total, 1),
                sorted[(int)Math.ceil(size * .95) - 1] / 1e6, sorted[size - 1] / 1e6, spikes);
        sampledAt = now;
    }
    public static Snapshot current() { return current; }
    public static void reset() {
        previous = 0; sampledAt = 0; size = 0; cursor = 0;
        current = new Snapshot(0, 0, 0, 0);
    }
}
