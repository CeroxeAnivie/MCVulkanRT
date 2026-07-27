package top.ceroxe.mcvulkanrt.integration.semantic;

import java.util.Objects;

/** One mechanically complete G6 decision with correctness and performance kept independent. */
public record RtSemanticClassification(
        RtSemanticFeature feature,
        RtSemanticVerdict verdict,
        RtGenericMapping mapping,
        RtUpdateGranularity updateGranularity,
        RtSemanticCostClass costClass,
        RtSemanticBlockReason blockReason,
        long requiredCapabilityMask,
        long requiredSnapshotCapabilityMask,
        long performanceDebtMask
) {
    public RtSemanticClassification {
        Objects.requireNonNull(feature, "feature");
        Objects.requireNonNull(verdict, "verdict");
        Objects.requireNonNull(mapping, "mapping");
        Objects.requireNonNull(updateGranularity, "updateGranularity");
        Objects.requireNonNull(costClass, "costClass");
        Objects.requireNonNull(blockReason, "blockReason");
        if ((performanceDebtMask & ~RtPerformanceDebt.knownMask()) != 0L) {
            throw new IllegalArgumentException("performance debt mask contains unknown bits");
        }
        if ((requiredCapabilityMask & ~RtRendererCapability.knownMask()) != 0L) {
            throw new IllegalArgumentException("required renderer capability mask contains unknown bits");
        }
        if ((requiredSnapshotCapabilityMask & ~RtSnapshotCapability.knownMask()) != 0L) {
            throw new IllegalArgumentException("required snapshot capability mask contains unknown bits");
        }
        if (verdict == RtSemanticVerdict.SUPPORTED && blockReason != RtSemanticBlockReason.NONE) {
            throw new IllegalArgumentException("SUPPORTED classification cannot carry a blocker");
        }
        if (verdict == RtSemanticVerdict.BLOCKED && blockReason == RtSemanticBlockReason.NONE) {
            throw new IllegalArgumentException("BLOCKED classification requires a reason");
        }
        if (verdict != RtSemanticVerdict.UNKNOWN && mapping == RtGenericMapping.NONE) {
            throw new IllegalArgumentException("a classified feature requires an exact generic mapping");
        }
        if (verdict == RtSemanticVerdict.UNKNOWN
                && blockReason != RtSemanticBlockReason.INTERNAL_UNCLASSIFIED) {
            throw new IllegalArgumentException("UNKNOWN classification requires an internal reason");
        }
        if (verdict == RtSemanticVerdict.BLOCKED
                && blockReason.category() == RtSemanticBlockReason.Category.INTERNAL) {
            throw new IllegalArgumentException("BLOCKED classification cannot hide an internal hole");
        }
    }

    static RtSemanticClassification unknown(RtSemanticFeature feature) {
        return new RtSemanticClassification(
                feature,
                RtSemanticVerdict.UNKNOWN,
                RtGenericMapping.NONE,
                RtUpdateGranularity.RESOURCE_EPOCH,
                RtSemanticCostClass.FRAME_CONSTANTS,
                RtSemanticBlockReason.INTERNAL_UNCLASSIFIED,
                0L,
                0L,
                0L
        );
    }

    public boolean hasDebt(RtPerformanceDebt debt) {
        Objects.requireNonNull(debt, "debt");
        return (performanceDebtMask & debt.bit()) != 0L;
    }

    /** Returns this decision only when a later compiler is permitted to consume the field. */
    public RtSemanticClassification requireSupported() {
        if (verdict != RtSemanticVerdict.SUPPORTED) {
            throw new RtSemanticBlockedException(feature, blockReason);
        }
        return this;
    }
}
