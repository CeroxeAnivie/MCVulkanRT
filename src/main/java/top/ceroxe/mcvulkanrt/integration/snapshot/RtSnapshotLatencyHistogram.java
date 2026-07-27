package top.ceroxe.mcvulkanrt.integration.snapshot;

/** Fixed allocation-free capture latency distribution with nearest-rank percentile bounds. */
final class RtSnapshotLatencyHistogram {
    private static final long[] UPPER_BOUNDS_NANOS = {
            250_000L, 500_000L, 750_000L, 1_000_000L,
            1_500_000L, 2_000_000L, 3_000_000L, 5_000_000L,
            10_000_000L, 20_000_000L, 50_000_000L, 100_000_000L,
            Long.MAX_VALUE
    };

    private final long[] counts = new long[UPPER_BOUNDS_NANOS.length];
    private long samples;

    void record(long elapsedNanos) {
        long value = Math.max(0L, elapsedNanos);
        int bucket = 0;
        while (bucket < UPPER_BOUNDS_NANOS.length - 1 && value > UPPER_BOUNDS_NANOS[bucket]) {
            bucket++;
        }
        if (counts[bucket] != Long.MAX_VALUE) counts[bucket]++;
        if (samples != Long.MAX_VALUE) samples++;
    }

    long samples() {
        return samples;
    }

    long percentileUpperBoundNanos(int percentile) {
        if (percentile <= 0 || percentile > 100) {
            throw new IllegalArgumentException("percentile must be within 1..100");
        }
        if (samples == 0L) return 0L;
        long rank = samples / 100L * percentile
                + (samples % 100L * percentile + 99L) / 100L;
        long cumulative = 0L;
        for (int index = 0; index < counts.length; index++) {
            cumulative = cumulative > Long.MAX_VALUE - counts[index]
                    ? Long.MAX_VALUE
                    : cumulative + counts[index];
            if (cumulative >= rank) return UPPER_BOUNDS_NANOS[index];
        }
        return Long.MAX_VALUE;
    }
}
