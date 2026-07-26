package top.ceroxe.mcvulkanrt.integration.authority;

/** Proves the fixed latency buckets and nearest-rank percentile boundaries. */
final class RtAuthorityLatencyHistogramSelfTestCases {
    private static final long[] FINITE_UPPER_BOUNDS_NANOS = {
            250_000L,
            500_000L,
            750_000L,
            1_000_000L,
            1_500_000L,
            2_000_000L,
            3_000_000L,
            5_000_000L,
            10_000_000L
    };

    private RtAuthorityLatencyHistogramSelfTestCases() {
    }

    static void runAll() {
        emptyHistogramHasNoPercentile();
        rejectsInvalidPercentiles();
        exactBoundsStayInTheirBucket();
        valuesAboveBoundsAdvanceToTheNextBucket();
        usesNearestRankWithoutRoundingDown();
    }

    private static void emptyHistogramHasNoPercentile() {
        RtAuthorityLatencyHistogram histogram = new RtAuthorityLatencyHistogram();
        equal(0L, histogram.percentileUpperBoundNanos(1), "empty P1");
        equal(0L, histogram.percentileUpperBoundNanos(100), "empty P100");
    }

    private static void rejectsInvalidPercentiles() {
        RtAuthorityLatencyHistogram histogram = new RtAuthorityLatencyHistogram();
        rejects(() -> histogram.percentileUpperBoundNanos(0), "zero percentile");
        rejects(() -> histogram.percentileUpperBoundNanos(101), "percentile above 100");
    }

    private static void exactBoundsStayInTheirBucket() {
        for (long upperBound : FINITE_UPPER_BOUNDS_NANOS) {
            RtAuthorityLatencyHistogram histogram = new RtAuthorityLatencyHistogram();
            histogram.record(upperBound);
            equal(upperBound, histogram.percentileUpperBoundNanos(100), "exact upper bound");
        }
    }

    private static void valuesAboveBoundsAdvanceToTheNextBucket() {
        for (int index = 0; index < FINITE_UPPER_BOUNDS_NANOS.length - 1; index++) {
            RtAuthorityLatencyHistogram histogram = new RtAuthorityLatencyHistogram();
            histogram.record(FINITE_UPPER_BOUNDS_NANOS[index] + 1L);
            equal(
                    FINITE_UPPER_BOUNDS_NANOS[index + 1],
                    histogram.percentileUpperBoundNanos(100),
                    "value above upper bound"
            );
        }

        RtAuthorityLatencyHistogram overflowBucket = new RtAuthorityLatencyHistogram();
        overflowBucket.record(FINITE_UPPER_BOUNDS_NANOS[FINITE_UPPER_BOUNDS_NANOS.length - 1] + 1L);
        equal(Long.MAX_VALUE, overflowBucket.percentileUpperBoundNanos(100), "overflow bucket");
    }

    private static void usesNearestRankWithoutRoundingDown() {
        RtAuthorityLatencyHistogram histogram = new RtAuthorityLatencyHistogram();
        for (int sample = 0; sample < 95; sample++) histogram.record(250_000L);
        for (int sample = 95; sample < 100; sample++) histogram.record(250_001L);

        equal(250_000L, histogram.percentileUpperBoundNanos(95), "nearest-rank P95");
        equal(500_000L, histogram.percentileUpperBoundNanos(96), "nearest-rank P96");
        equal(500_000L, histogram.percentileUpperBoundNanos(100), "nearest-rank P100");
    }

    private static void rejects(Runnable action, String label) {
        try {
            action.run();
            throw new AssertionError(label + " did not reject invalid input");
        } catch (IllegalArgumentException expected) {
            // A stable typed failure is the contract; exception text is not diagnostic state.
        }
    }

    private static void equal(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError(label + ": expected=" + expected + ", actual=" + actual);
        }
    }
}
