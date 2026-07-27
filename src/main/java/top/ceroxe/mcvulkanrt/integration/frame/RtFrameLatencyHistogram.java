package top.ceroxe.mcvulkanrt.integration.frame;

/** Allocation-free latency distribution with uncapped maximum and second maximum. */
final class RtFrameLatencyHistogram {
    private static final long[] UPPER_BOUNDS = {
            10_000L, 25_000L, 50_000L, 100_000L, 250_000L, 500_000L,
            1_000_000L, 2_000_000L, 5_000_000L, 10_000_000L, 20_000_000L,
            50_000_000L, 100_000_000L, 250_000_000L, 500_000_000L,
            1_000_000_000L
    };
    private final long[] counts = new long[UPPER_BOUNDS.length + 1];
    private long samples;
    private long maximum;
    private long secondMaximum;

    void record(long nanos) {
        long value = Math.max(0L, nanos);
        int bucket = 0;
        while (bucket < UPPER_BOUNDS.length && value > UPPER_BOUNDS[bucket]) bucket++;
        if (counts[bucket] != Long.MAX_VALUE) counts[bucket]++;
        if (samples != Long.MAX_VALUE) samples++;
        if (value >= maximum) {
            secondMaximum = maximum;
            maximum = value;
        } else if (value > secondMaximum) {
            secondMaximum = value;
        }
    }

    long p95UpperBound() {
        if (samples == 0L) return 0L;
        long target = samples / 100L * 95L
                + (samples % 100L * 95L + 99L) / 100L;
        long cumulative = 0L;
        for (int index = 0; index < counts.length; index++) {
            cumulative = cumulative > Long.MAX_VALUE - counts[index]
                    ? Long.MAX_VALUE : cumulative + counts[index];
            if (cumulative >= target) {
                return index == UPPER_BOUNDS.length ? Long.MAX_VALUE : UPPER_BOUNDS[index];
            }
        }
        throw new AssertionError("frame latency histogram count drift");
    }

    long maximum() {
        return maximum;
    }

    long secondMaximum() {
        return secondMaximum;
    }
}
