package top.ceroxe.mcvulkanrt.integration.semantic;

import java.util.Objects;

/** Immutable G6 evidence; indexed lookup avoids maps and string parsing in later gates. */
public final class RtSemanticGateReport {
    private static final long FINGERPRINT_SEED = 0xcbf2_9ce4_8422_2325L;
    private static final long FINGERPRINT_PRIME = 0x0000_0100_0000_01b3L;
    private static final RtSemanticFeature[] FEATURES = RtSemanticFeature.values();

    private final RtRendererCapabilityMatrix capabilityMatrix;
    private final RtSnapshotCapabilityMatrix snapshotCapabilityMatrix;
    private final RtSemanticClassification[] classifications;
    private final int classifiedCount;
    private final int supportedCount;
    private final int blockedCount;
    private final int unknownCount;
    private final int missingCount;
    private final int duplicateCount;
    private final int blockedByApiCount;
    private final int blockedByInputCount;
    private final int blockedByOwnerCount;
    private final int highCostFeatureCount;
    private final int debtFeatureCount;
    private final int debtOccurrenceCount;
    private final long fingerprint;

    RtSemanticGateReport(
            RtRendererCapabilityMatrix capabilityMatrix,
            RtSnapshotCapabilityMatrix snapshotCapabilityMatrix,
            RtSemanticClassification[] classifications,
            int duplicateCount
    ) {
        this.capabilityMatrix = Objects.requireNonNull(capabilityMatrix, "capabilityMatrix");
        this.snapshotCapabilityMatrix = Objects.requireNonNull(
                snapshotCapabilityMatrix, "snapshotCapabilityMatrix");
        this.classifications = Objects.requireNonNull(classifications, "classifications").clone();
        if (this.classifications.length != FEATURES.length) {
            throw new IllegalArgumentException("classification table must match feature cardinality");
        }
        if (duplicateCount < 0) throw new IllegalArgumentException("duplicateCount must be non-negative");
        this.duplicateCount = duplicateCount;

        int classified = 0;
        int supported = 0;
        int blocked = 0;
        int unknown = 0;
        int missing = 0;
        int blockedByApi = 0;
        int blockedByInput = 0;
        int blockedByOwner = 0;
        int highCost = 0;
        int debtFeatures = 0;
        int debtOccurrences = 0;
        long hash = mix(FINGERPRINT_SEED, capabilityMatrix.supportedMask());
        hash = mix(hash, capabilityMatrix.unsupportedMask());
        hash = mix(hash, capabilityMatrix.probeStatus().ordinal());
        hash = mix(hash, capabilityMatrix.apiVersion().hashCode());
        hash = mix(hash, snapshotCapabilityMatrix.capabilityMask());

        for (RtSemanticFeature feature : FEATURES) {
            RtSemanticClassification classification = this.classifications[feature.ordinal()];
            hash = mix(hash, feature.ordinal());
            if (classification == null) {
                missing++;
                hash = mix(hash, -1L);
                continue;
            }
            classified++;
            if (classification.feature() != feature) {
                throw new IllegalArgumentException("classification slot does not match its feature");
            }
            switch (classification.verdict()) {
                case SUPPORTED -> supported++;
                case BLOCKED -> {
                    blocked++;
                    switch (classification.blockReason().category()) {
                        case API -> blockedByApi++;
                        case INPUT -> blockedByInput++;
                        case OWNER -> blockedByOwner++;
                        default -> {
                        }
                    }
                }
                case UNKNOWN -> unknown++;
            }
            if (classification.costClass().highCost()) highCost++;
            if (classification.performanceDebtMask() != 0L) {
                debtFeatures++;
                debtOccurrences += Long.bitCount(classification.performanceDebtMask());
            }
            hash = mix(hash, classification.verdict().ordinal());
            hash = mix(hash, classification.mapping().ordinal());
            hash = mix(hash, classification.updateGranularity().ordinal());
            hash = mix(hash, classification.costClass().ordinal());
            hash = mix(hash, classification.blockReason().ordinal());
            hash = mix(hash, classification.requiredCapabilityMask());
            hash = mix(hash, classification.requiredSnapshotCapabilityMask());
            hash = mix(hash, classification.performanceDebtMask());
        }
        classifiedCount = classified;
        supportedCount = supported;
        blockedCount = blocked;
        unknownCount = unknown;
        missingCount = missing;
        blockedByApiCount = blockedByApi;
        blockedByInputCount = blockedByInput;
        blockedByOwnerCount = blockedByOwner;
        highCostFeatureCount = highCost;
        debtFeatureCount = debtFeatures;
        debtOccurrenceCount = debtOccurrences;
        fingerprint = hash;
    }

    public RtRendererCapabilityMatrix capabilityMatrix() {
        return capabilityMatrix;
    }

    public RtSnapshotCapabilityMatrix snapshotCapabilityMatrix() {
        return snapshotCapabilityMatrix;
    }

    public int featureCount() {
        return classifications.length;
    }

    public int classifiedCount() {
        return classifiedCount;
    }

    public int supportedCount() {
        return supportedCount;
    }

    public int blockedCount() {
        return blockedCount;
    }

    public int unknownCount() {
        return unknownCount;
    }

    public int missingCount() {
        return missingCount;
    }

    public int duplicateCount() {
        return duplicateCount;
    }

    public int blockedByApiCount() {
        return blockedByApiCount;
    }

    public int blockedByInputCount() {
        return blockedByInputCount;
    }

    public int blockedByOwnerCount() {
        return blockedByOwnerCount;
    }

    public int highCostFeatureCount() {
        return highCostFeatureCount;
    }

    public int debtFeatureCount() {
        return debtFeatureCount;
    }

    public int debtOccurrenceCount() {
        return debtOccurrenceCount;
    }

    public long fingerprint() {
        return fingerprint;
    }

    /** True when every inventory slot is explicitly SUPPORTED or BLOCKED exactly once. */
    public boolean classificationComplete() {
        return classifiedCount == classifications.length
                && unknownCount == 0
                && missingCount == 0
                && duplicateCount == 0;
    }

    /** G6 additionally requires the audited API metadata and public contract probe to be valid. */
    public boolean scopePassed() {
        return classificationComplete()
                && capabilityMatrix.probeStatus() == RtRendererCapabilityMatrix.ProbeStatus.PASSED
                && capabilityMatrix.unknownCount() == 0;
    }

    public boolean gateFailed() {
        return !scopePassed();
    }

    /** Stronger future cutover condition; intentionally false while blockers or debts remain. */
    public boolean replacementReady() {
        return scopePassed() && blockedCount == 0 && debtFeatureCount == 0;
    }

    public RtSemanticClassification classification(RtSemanticFeature feature) {
        Objects.requireNonNull(feature, "feature");
        return classifications[feature.ordinal()];
    }

    public RtSemanticClassification requireSupported(RtSemanticFeature feature) {
        RtSemanticClassification classification = classification(feature);
        if (classification == null) {
            throw new IllegalStateException("semantic feature was not classified: " + feature);
        }
        return classification.requireSupported();
    }

    public int blockedReasonCount(RtSemanticBlockReason reason) {
        Objects.requireNonNull(reason, "reason");
        int count = 0;
        for (RtSemanticClassification classification : classifications) {
            if (classification != null && classification.blockReason() == reason) count++;
        }
        return count;
    }

    public int debtCount(RtPerformanceDebt debt) {
        Objects.requireNonNull(debt, "debt");
        int count = 0;
        for (RtSemanticClassification classification : classifications) {
            if (classification != null && classification.hasDebt(debt)) count++;
        }
        return count;
    }

    public RtSemanticClassification[] classifications() {
        return classifications.clone();
    }

    private static long mix(long hash, long value) {
        long mixed = hash;
        for (int shift = 0; shift < Long.SIZE; shift += Byte.SIZE) {
            mixed ^= value >>> shift & 0xffL;
            mixed *= FINGERPRINT_PRIME;
        }
        return mixed;
    }
}
