package top.ceroxe.mcvulkanrt.integration.semantic;

/** G6 exhaustive correctness, fault and cold-path performance entry point. */
public final class RtSemanticGateSelfTest {
    private RtSemanticGateSelfTest() {
    }

    public static void main(String[] args) {
        long started = System.nanoTime();
        RtSemanticContractSelfTestCases.runAll();
        RtSemanticPerformanceSelfTestCases.PerformanceSample performance =
                RtSemanticPerformanceSelfTestCases.runAll();
        RtSemanticGateReport report = RtSemanticGate.audited052();
        System.out.printf(
                "G6_HOST_PASS features=%d supported=%d blocked=%d blockedByApi=%d "
                        + "blockedByInput=%d unknown=%d missing=%d duplicate=%d "
                        + "highCost=%d debtFeatures=%d debtOccurrences=%d fingerprint=%s "
                        + "evaluationsPerSecond=%d allocatedBytesPerEvaluation=%d "
                        + "lookupsPerSecond=%d lookupAllocatedBytes=%d elapsedNanos=%d%n",
                report.featureCount(), report.supportedCount(), report.blockedCount(),
                report.blockedByApiCount(), report.blockedByInputCount(),
                report.unknownCount(), report.missingCount(), report.duplicateCount(),
                report.highCostFeatureCount(), report.debtFeatureCount(),
                report.debtOccurrenceCount(), Long.toUnsignedString(report.fingerprint(), 16),
                performance.evaluationsPerSecond(), performance.allocatedBytesPerEvaluation(),
                performance.lookupsPerSecond(), performance.lookupAllocatedBytes(),
                System.nanoTime() - started
        );
    }
}
