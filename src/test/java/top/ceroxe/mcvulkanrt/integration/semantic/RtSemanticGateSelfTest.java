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
        RtSemanticGateReport report = RtSemanticGate.production();
        RtSemanticGateReport incompleteInputBaseline = RtSemanticGate.auditedBaseScene();
        if (!report.scopePassed() || report.blockedCount() != 0
                || report.supportedCount() != report.featureCount()) {
            throw new AssertionError("capture-first G6 production semantic surface is incomplete");
        }
        System.out.printf(
                "G6_HOST_PASS features=%d supported=%d blocked=%d blockedByApi=%d "
                        + "blockedByInput=%d unknown=%d missing=%d duplicate=%d "
                        + "incompleteInputBaselineBlocked=%d highCost=%d debtFeatures=%d "
                        + "debtOccurrences=%d fingerprint=%s "
                        + "evaluationsPerSecond=%d allocatedBytesPerEvaluation=%d "
                        + "lookupsPerSecond=%d lookupAllocatedBytes=%d elapsedNanos=%d%n",
                report.featureCount(), report.supportedCount(), report.blockedCount(),
                report.blockedByApiCount(), report.blockedByInputCount(),
                report.unknownCount(), report.missingCount(), report.duplicateCount(),
                incompleteInputBaseline.blockedCount(), report.highCostFeatureCount(),
                report.debtFeatureCount(),
                report.debtOccurrenceCount(), Long.toUnsignedString(report.fingerprint(), 16),
                performance.evaluationsPerSecond(), performance.allocatedBytesPerEvaluation(),
                performance.lookupsPerSecond(), performance.lookupAllocatedBytes(),
                System.nanoTime() - started
        );
    }
}
