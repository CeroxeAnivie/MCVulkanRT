package top.ceroxe.mcvulkanrt.integration.authority;

/** Host-only G3 convergence, ABA, fault, diagnostic, and joint G2-G3 performance gate. */
public final class RtAuthorityRegistrySelfTest {
    private RtAuthorityRegistrySelfTest() {
    }

    public static void main(String[] args) throws Exception {
        long started = System.nanoTime();
        RtAuthorityRegistryChunkSelfTestCases.runAll();
        RtAuthorityRegistryActorSelfTestCases.runAll();
        RtAuthorityRegistryFaultSelfTestCases.runAll();
        RtAuthorityLatencyHistogramSelfTestCases.runAll();
        RtAuthorityRegistryPerformanceSelfTestCases.PerformanceSample performance =
                RtAuthorityRegistryPerformanceSelfTestCases.run();
        RtRetirementLifecycleSelfTestCases.runRegistryCases();
        RtRetirementLifecycleSelfTestCases.RetirementPerformanceSample retirementPerformance =
                RtRetirementLifecycleSelfTestCases.runRetirementPerformance();
        System.out.printf(
                "G3_HOST_PASS events=%d elapsedNanos=%d eventsPerSecond=%d allocatedBytes=%d maxBatchWallNanos=%d secondMaxBatchWallNanos=%d p95BatchWallNanos=%d chunkBurstEvents=%d chunkBurstAllocatedBytes=%d chunkBurstMaxBatchWallNanos=%d chunkBurstSecondMaxBatchWallNanos=%d chunkBurstP95BatchWallNanos=%d chunkBurstReconcilePasses=%d chunkBurstMaxReconcileNanos=%d chunkBurstSecondMaxReconcileNanos=%d chunkBurstP95ReconcileNanos=%d chunkBurstPeakPendingChunks=%d retirementSamples=%d retirementRecordsPerSample=%d retirementP95Nanos=%d retirementMaxNanos=%d retirementAllocatedBytes=%d totalNanos=%d%n",
                performance.events(),
                performance.elapsedNanos(),
                performance.eventsPerSecond(),
                performance.allocatedBytes(),
                performance.maximumBatchWallNanos(),
                performance.secondMaximumBatchWallNanos(),
                performance.p95BatchWallNanos(),
                performance.chunkBurstEvents(),
                performance.chunkBurstAllocatedBytes(),
                performance.chunkBurstMaximumBatchWallNanos(),
                performance.chunkBurstSecondMaximumBatchWallNanos(),
                performance.chunkBurstP95BatchWallNanos(),
                performance.chunkBurstReconciliationPasses(),
                performance.chunkBurstMaximumReconciliationNanos(),
                performance.chunkBurstSecondMaximumReconciliationNanos(),
                performance.chunkBurstP95ReconciliationNanos(),
                performance.chunkBurstMaximumPendingChunks(),
                retirementPerformance.samples(),
                retirementPerformance.recordsPerSample(),
                retirementPerformance.p95Nanos(),
                retirementPerformance.maximumNanos(),
                retirementPerformance.maximumAllocatedBytes(),
                System.nanoTime() - started
        );
    }
}
