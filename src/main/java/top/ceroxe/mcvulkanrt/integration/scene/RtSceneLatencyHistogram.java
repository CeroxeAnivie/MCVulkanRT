package top.ceroxe.mcvulkanrt.integration.scene;

/** Fixed allocation-free latency distribution for G8 assembly and asynchronous apply evidence. */
final class RtSceneLatencyHistogram {
    private static final long[] UPPER_BOUNDS_NANOS = {
            50_000L, 100_000L, 250_000L, 500_000L, 750_000L, 1_000_000L,
            1_500_000L, 2_000_000L, 3_000_000L, 5_000_000L, 10_000_000L,
            20_000_000L, 50_000_000L, 100_000_000L, 250_000_000L,
            500_000_000L, 1_000_000_000L, Long.MAX_VALUE
    };

    private final long[] counts = new long[UPPER_BOUNDS_NANOS.length];
    private long samples;
    private long maximum;
    private long secondMaximum;

    void record(long elapsedNanos) {
        long value = Math.max(0L, elapsedNanos);
        int bucket = 0;
        while (bucket < UPPER_BOUNDS_NANOS.length - 1 && value > UPPER_BOUNDS_NANOS[bucket]) {
            bucket++;
        }
        if (counts[bucket] != Long.MAX_VALUE) counts[bucket]++;
        if (samples != Long.MAX_VALUE) samples++;
        if (value > maximum) {
            secondMaximum = maximum;
            maximum = value;
        } else if (value > secondMaximum) {
            secondMaximum = value;
        }
    }

    long p95UpperBound() {
        if (samples == 0L) return 0L;
        long rank = samples / 20L * 19L + (samples % 20L * 19L + 19L) / 20L;
        long cumulative = 0L;
        for (int index = 0; index < counts.length; index++) {
            cumulative = cumulative > Long.MAX_VALUE - counts[index]
                    ? Long.MAX_VALUE : cumulative + counts[index];
            if (cumulative >= rank) return UPPER_BOUNDS_NANOS[index];
        }
        return Long.MAX_VALUE;
    }

    long maximum() {
        return maximum;
    }

    long secondMaximum() {
        return secondMaximum;
    }
}
