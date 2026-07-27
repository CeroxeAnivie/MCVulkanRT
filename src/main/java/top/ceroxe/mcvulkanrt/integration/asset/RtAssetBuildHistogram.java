package top.ceroxe.mcvulkanrt.integration.asset;

final class RtAssetBuildHistogram {
    private final long[] buckets = new long[64];
    private long samples;
    private long maximum;
    private long secondMaximum;

    synchronized void record(long nanos) {
        long value = Math.max(0L, nanos);
        int bucket = value == 0L ? 0 : 64 - Long.numberOfLeadingZeros(value);
        buckets[Math.min(bucket, buckets.length - 1)]++;
        samples++;
        if (value >= maximum) {
            secondMaximum = maximum;
            maximum = value;
        } else if (value > secondMaximum) {
            secondMaximum = value;
        }
    }

    synchronized long p95UpperBound() {
        if (samples == 0L) return 0L;
        long target = Math.max(1L, (samples * 95L + 99L) / 100L);
        long cumulative = 0L;
        for (int bucket = 0; bucket < buckets.length; bucket++) {
            cumulative += buckets[bucket];
            if (cumulative >= target) {
                if (bucket == 0) return 0L;
                if (bucket >= 63) return Long.MAX_VALUE;
                return 1L << bucket;
            }
        }
        throw new IllegalStateException("latency histogram sample accounting diverged");
    }

    synchronized long maximum() {
        return maximum;
    }

    synchronized long secondMaximum() {
        return secondMaximum;
    }
}
