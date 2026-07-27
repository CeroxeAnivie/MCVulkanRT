package top.ceroxe.mcvulkanrt.integration.scene;

/** Exact boundary and tail-order tests for the allocation-free G8 latency evidence. */
public final class RtSceneLatencyHistogramSelfTestCases {
    private RtSceneLatencyHistogramSelfTestCases() {
    }

    public static void runAll() {
        RtSceneLatencyHistogram histogram = new RtSceneLatencyHistogram();
        check(histogram.p95UpperBound() == 0L
                        && histogram.maximum() == 0L
                        && histogram.secondMaximum() == 0L,
                "empty G8 histogram did not report exact zero sentinels");

        for (int index = 0; index < 19; index++) histogram.record(50_000L);
        histogram.record(50_001L);
        check(histogram.p95UpperBound() == 50_000L
                        && histogram.maximum() == 50_001L
                        && histogram.secondMaximum() == 50_000L,
                "G8 histogram equality boundary or nearest-rank P95 is incorrect");

        histogram.record(60_000L);
        check(histogram.p95UpperBound() == 100_000L
                        && histogram.maximum() == 60_000L
                        && histogram.secondMaximum() == 50_001L,
                "G8 histogram tail order did not preserve maximum and second maximum");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
