package top.ceroxe.mcvulkanrt.integration.semantic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Cold-path G6 export; classification never enters a render or snapshot hot loop. */
public final class RtSemanticReporter {
    public static final String RUNTIME_MARKER = "MCVulkanRT G6 semantic expressibility";
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G6");

    private RtSemanticReporter() {
    }

    /** Reports the cumulative capture-first G6 surface installed by the active runtime. */
    public static void reportG6Installed() {
        report(RtSemanticGate.runtimeG6());
    }

    /** Reports the production surface backed by the same complete G6 semantic input owners. */
    public static void reportInstalled() {
        report(RtSemanticGate.production());
    }

    static void report(RtSemanticGateReport report) {
        String scopeVerdict = report.scopePassed() ? "PASS" : "FAIL";
        LOGGER.info(
                "{} installed: scopeVerdict={}, replacementReady={}, apiVersion={}, apiProbe={}, apiCapabilities=supported:0x{}/unsupported:0x{}/unknown:0x{}, snapshotCapabilityMask={}, features={}, classified={}, supported={}, blocked={}, unknown={}, missing={}, duplicate={}, blockedBy=api:{}/input:{}/owner:{}, highCostFeatures={}, debtFeatures={}, debtOccurrences={}, fingerprint={}",
                RUNTIME_MARKER,
                scopeVerdict,
                report.replacementReady(),
                report.capabilityMatrix().apiVersion(),
                report.capabilityMatrix().probeStatus(),
                Long.toUnsignedString(report.capabilityMatrix().supportedMask(), 16),
                Long.toUnsignedString(report.capabilityMatrix().unsupportedMask(), 16),
                Long.toUnsignedString(report.capabilityMatrix().unknownMask(), 16),
                Long.toUnsignedString(report.snapshotCapabilityMatrix().capabilityMask(), 16),
                report.featureCount(),
                report.classifiedCount(),
                report.supportedCount(),
                report.blockedCount(),
                report.unknownCount(),
                report.missingCount(),
                report.duplicateCount(),
                report.blockedByApiCount(),
                report.blockedByInputCount(),
                report.blockedByOwnerCount(),
                report.highCostFeatureCount(),
                report.debtFeatureCount(),
                report.debtOccurrenceCount(),
                Long.toUnsignedString(report.fingerprint(), 16)
        );
        for (RtSemanticBlockReason reason : RtSemanticBlockReason.values()) {
            // NONE belongs to SUPPORTED classifications. Exporting it with the blocker label
            // makes the aggregate ledger exceed blockedCount even though the table is correct.
            if (reason == RtSemanticBlockReason.NONE) continue;
            int count = report.blockedReasonCount(reason);
            if (count > 0) LOGGER.info("{} blocker: reason={}, features={}", RUNTIME_MARKER, reason, count);
        }
        for (RtPerformanceDebt debt : RtPerformanceDebt.values()) {
            int count = report.debtCount(debt);
            if (count > 0) LOGGER.info("{} performanceDebt: debt={}, features={}", RUNTIME_MARKER, debt, count);
        }
        if (LOGGER.isDebugEnabled()) {
            for (RtSemanticClassification classification : report.classifications()) {
                LOGGER.debug(
                        "{} feature: name={}, domain={}, verdict={}, mapping={}, granularity={}, cost={}, blocker={}, apiMask={}, snapshotMask={}, debtMask={}",
                        RUNTIME_MARKER,
                        classification.feature(), classification.feature().domain(),
                        classification.verdict(), classification.mapping(),
                        classification.updateGranularity(), classification.costClass(),
                        classification.blockReason(),
                        Long.toUnsignedString(classification.requiredCapabilityMask(), 16),
                        Long.toUnsignedString(classification.requiredSnapshotCapabilityMask(), 16),
                        Long.toUnsignedString(classification.performanceDebtMask(), 16)
                );
            }
        }
    }
}
