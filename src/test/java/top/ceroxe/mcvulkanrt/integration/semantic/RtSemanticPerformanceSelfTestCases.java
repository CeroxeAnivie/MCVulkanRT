package top.ceroxe.mcvulkanrt.integration.semantic;

import com.sun.management.ThreadMXBean;

import java.lang.management.ManagementFactory;

import static top.ceroxe.mcvulkanrt.integration.semantic.RtSemanticContractSelfTestCases.check;

/** Verifies that G6 remains a bounded cold-path gate with allocation-free ordinal lookup. */
final class RtSemanticPerformanceSelfTestCases {
    private static final int EVALUATION_WARMUP = 2_000;
    private static final int EVALUATIONS = 20_000;
    private static final int LOOKUP_WARMUP = 100_000;
    private static final int LOOKUPS = 2_000_000;
    private static volatile long blackHole;

    private RtSemanticPerformanceSelfTestCases() {
    }

    static PerformanceSample runAll() {
        RtRendererCapabilityMatrix matrix = RtRendererCapabilityMatrix.audited102();
        for (int i = 0; i < EVALUATION_WARMUP; i++) {
            blackHole ^= RtSemanticGate.evaluate(matrix).fingerprint();
        }

        ThreadMXBean allocationBean = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long allocatedBefore = allocatedBytes(allocationBean, threadId);
        long evaluationStarted = System.nanoTime();
        for (int i = 0; i < EVALUATIONS; i++) {
            blackHole ^= RtSemanticGate.evaluate(matrix).fingerprint();
        }
        long evaluationElapsed = System.nanoTime() - evaluationStarted;
        long allocatedAfter = allocatedBytes(allocationBean, threadId);
        long evaluationsPerSecond = rate(EVALUATIONS, evaluationElapsed);
        long bytesPerEvaluation = allocatedBefore < 0L || allocatedAfter < allocatedBefore
                ? -1L : (allocatedAfter - allocatedBefore) / EVALUATIONS;
        check(evaluationsPerSecond >= 20_000L,
                "G6 cold evaluation throughput regressed: " + evaluationsPerSecond + "/s");
        check(bytesPerEvaluation < 0L || bytesPerEvaluation <= 16_384L,
                "G6 cold evaluation allocated more than 16 KiB: " + bytesPerEvaluation);

        RtSemanticGateReport cached = RtSemanticGate.auditedBaseScene();
        RtSemanticFeature[] features = RtSemanticFeature.values();
        for (int i = 0; i < LOOKUP_WARMUP; i++) {
            blackHole += cached.classification(features[i % features.length]).performanceDebtMask();
        }
        allocatedBefore = allocatedBytes(allocationBean, threadId);
        long lookupStarted = System.nanoTime();
        for (int i = 0; i < LOOKUPS; i++) {
            blackHole += cached.classification(features[i % features.length]).performanceDebtMask();
        }
        long lookupElapsed = System.nanoTime() - lookupStarted;
        allocatedAfter = allocatedBytes(allocationBean, threadId);
        long lookupsPerSecond = rate(LOOKUPS, lookupElapsed);
        long lookupAllocated = allocatedBefore < 0L || allocatedAfter < allocatedBefore
                ? -1L : allocatedAfter - allocatedBefore;
        check(lookupsPerSecond >= 10_000_000L,
                "G6 ordinal lookup throughput regressed: " + lookupsPerSecond + "/s");
        check(lookupAllocated < 0L || lookupAllocated <= 16_384L,
                "G6 ordinal lookup allocated unexpectedly: " + lookupAllocated);
        return new PerformanceSample(
                evaluationsPerSecond,
                bytesPerEvaluation,
                lookupsPerSecond,
                lookupAllocated
        );
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof ThreadMXBean allocationBean)
                || !allocationBean.isThreadAllocatedMemorySupported()) {
            return null;
        }
        if (!allocationBean.isThreadAllocatedMemoryEnabled()) {
            try {
                allocationBean.setThreadAllocatedMemoryEnabled(true);
            } catch (SecurityException unsupported) {
                return null;
            }
        }
        return allocationBean;
    }

    private static long allocatedBytes(ThreadMXBean bean, long threadId) {
        return bean == null ? -1L : bean.getThreadAllocatedBytes(threadId);
    }

    private static long rate(long operations, long elapsedNanos) {
        return Math.round(operations * 1_000_000_000.0 / Math.max(1L, elapsedNanos));
    }

    record PerformanceSample(
            long evaluationsPerSecond,
            long allocatedBytesPerEvaluation,
            long lookupsPerSecond,
            long lookupAllocatedBytes
    ) {
    }
}
