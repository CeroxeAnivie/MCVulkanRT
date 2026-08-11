package top.ceroxe.mcvulkanrt.integration.semantic;

import java.util.Objects;

/** Stateless G6 classifier over the closed feature inventory and audited capability matrix. */
public final class RtSemanticGate {
    private static final RtSemanticFeature[] FEATURES = RtSemanticFeature.values();
    private static final RtSnapshotCapability[] SNAPSHOT_CAPABILITIES =
            RtSnapshotCapability.values();
    private static final RtRendererCapability[] RENDERER_CAPABILITIES =
            RtRendererCapability.values();

    private RtSemanticGate() {
    }

    public static RtSemanticGateReport auditedBaseScene() {
        return AuditedBaseSceneHolder.REPORT;
    }

    public static RtSemanticGateReport audited102() {
        return AuditedBaseSceneHolder.REPORT;
    }

    /** Audited 1.0.2 renderer capabilities paired with every capture-first G6 input owner. */
    public static RtSemanticGateReport auditedCaptureFirstG6() {
        return AuditedCaptureFirstG6Holder.REPORT;
    }

    /** Runtime G6 proof: the loaded public API probe paired with every installed G6 input owner. */
    public static RtSemanticGateReport runtimeG6() {
        return RuntimeG6Holder.REPORT;
    }

    public static RtSemanticGateReport production() {
        return ProductionHolder.REPORT;
    }

    public static RtSemanticGateReport evaluate(RtRendererCapabilityMatrix capabilities) {
        return evaluate(capabilities, RtSnapshotCapabilityMatrix.baseScene());
    }

    public static RtSemanticGateReport evaluate(
            RtRendererCapabilityMatrix capabilities,
            RtSnapshotCapabilityMatrix snapshots
    ) {
        Objects.requireNonNull(capabilities, "capabilities");
        Objects.requireNonNull(snapshots, "snapshots");
        RtSemanticClassification[] entries = new RtSemanticClassification[FEATURES.length];
        for (RtSemanticFeature feature : FEATURES) {
            entries[feature.ordinal()] = classify(feature, capabilities, snapshots);
        }
        return audit(capabilities, snapshots, entries);
    }

    static RtSemanticGateReport audit(
            RtRendererCapabilityMatrix capabilities,
            RtSnapshotCapabilityMatrix snapshots,
            RtSemanticClassification... candidates
    ) {
        Objects.requireNonNull(capabilities, "capabilities");
        Objects.requireNonNull(snapshots, "snapshots");
        Objects.requireNonNull(candidates, "candidates");
        RtSemanticClassification[] slots = new RtSemanticClassification[FEATURES.length];
        int duplicates = 0;
        for (RtSemanticClassification candidate : candidates) {
            if (candidate == null) continue;
            int index = candidate.feature().ordinal();
            if (slots[index] != null) {
                duplicates++;
            } else {
                slots[index] = candidate;
            }
        }
        return new RtSemanticGateReport(capabilities, snapshots, slots, duplicates);
    }

    private static RtSemanticClassification classify(
            RtSemanticFeature feature,
            RtRendererCapabilityMatrix capabilities,
            RtSnapshotCapabilityMatrix snapshots
    ) {
        RtSemanticBlockReason blocker = baselineBlocker(capabilities);
        if (blocker == RtSemanticBlockReason.NONE) {
            blocker = missingCapability(feature.requiredCapabilities(), capabilities);
        }
        if (blocker == RtSemanticBlockReason.NONE) {
            blocker = missingSnapshotInput(feature.requiredSnapshotCapabilities(), snapshots);
        }
        RtSemanticVerdict verdict = blocker == RtSemanticBlockReason.NONE
                ? RtSemanticVerdict.SUPPORTED
                : RtSemanticVerdict.BLOCKED;
        long debt = RtSemanticDebtModel.debtMask(feature.mapping(), feature.costClass(), capabilities);
        return new RtSemanticClassification(
                feature,
                verdict,
                feature.mapping(),
                feature.granularity(),
                feature.costClass(),
                blocker,
                feature.requiredCapabilities(),
                feature.requiredSnapshotCapabilities(),
                debt
        );
    }

    private static RtSemanticBlockReason missingSnapshotInput(
            long requiredMask,
            RtSnapshotCapabilityMatrix snapshots
    ) {
        for (RtSnapshotCapability required : SNAPSHOT_CAPABILITIES) {
            if ((requiredMask & required.bit()) == 0L || snapshots.supports(required)) continue;
            return switch (required) {
                case ANIMATION_CLOCK -> RtSemanticBlockReason.INPUT_ANIMATION_CLOCK;
                case ENTITY_RENDER_STATE -> RtSemanticBlockReason.INPUT_ENTITY_RENDER_STATE;
                case BLOCK_ENTITY_RENDER_STATE ->
                        RtSemanticBlockReason.INPUT_BLOCK_ENTITY_RENDER_STATE;
                case TRANSIENT_RENDER_STATE -> RtSemanticBlockReason.INPUT_TRANSIENT_RENDER_STATE;
                case FRAME_ENVIRONMENT -> RtSemanticBlockReason.INPUT_FRAME_ENVIRONMENT;
                case IMMUTABLE_RESOLVED_BLOCK_ASSETS ->
                        RtSemanticBlockReason.INPUT_RESOLVED_BLOCK_ASSETS;
                case EXACT_MODEL_TINTS -> RtSemanticBlockReason.INPUT_EXACT_MODEL_TINTS;
                case IMMUTABLE_RESOLVED_FLUID_ASSETS ->
                        RtSemanticBlockReason.INPUT_RESOLVED_FLUID_ASSETS;
                case SECTION_AMBIENT_OCCLUSION ->
                        RtSemanticBlockReason.INPUT_SECTION_AMBIENT_OCCLUSION;
                case ENTITY_IDENTITY_TRANSFORM_BOUNDS, ENTITY_PACKED_LIGHT ->
                        RtSemanticBlockReason.INPUT_ENTITY_COMMON_SNAPSHOT;
                case BLOCK_ENTITY_COMMON_STATE, BLOCK_ENTITY_PACKED_LIGHT ->
                        RtSemanticBlockReason.INPUT_BLOCK_ENTITY_COMMON_SNAPSHOT;
                default -> RtSemanticBlockReason.INPUT_SECTION_SNAPSHOT;
            };
        }
        return RtSemanticBlockReason.NONE;
    }

    private static RtSemanticBlockReason baselineBlocker(RtRendererCapabilityMatrix capabilities) {
        if (capabilities.probeStatus() == RtRendererCapabilityMatrix.ProbeStatus.PASSED
                && capabilities.unknownMask() != 0L) {
            return RtSemanticBlockReason.API_CAPABILITY_UNKNOWN;
        }
        return switch (capabilities.probeStatus()) {
            case PASSED -> RtSemanticBlockReason.NONE;
            case METADATA_MISSING, BASELINE_MISMATCH -> RtSemanticBlockReason.API_BASELINE_MISMATCH;
            case LINKAGE_FAILURE, CONTRACT_FAILURE ->
                    RtSemanticBlockReason.API_PUBLIC_CONTRACT_PROBE_FAILED;
        };
    }

    private static RtSemanticBlockReason missingCapability(
            long requiredMask,
            RtRendererCapabilityMatrix capabilities
    ) {
        for (RtRendererCapability capability : RENDERER_CAPABILITIES) {
            if ((requiredMask & capability.bit()) != 0L && !capabilities.supports(capability)) {
                RtSemanticBlockReason reason = capability.missingReason();
                if (reason == RtSemanticBlockReason.NONE) {
                    throw new IllegalStateException("performance capability used as correctness requirement");
                }
                return reason;
            }
        }
        return RtSemanticBlockReason.NONE;
    }

    private static final class AuditedBaseSceneHolder {
        private static final RtSemanticGateReport REPORT =
                evaluate(RtRendererCapabilityMatrix.audited102());
    }

    private static final class AuditedCaptureFirstG6Holder {
        private static final RtSemanticGateReport REPORT = evaluate(
                RtRendererCapabilityMatrix.audited102(),
                RtSnapshotCapabilityMatrix.captureFirstG6());
    }

    private static final class RuntimeG6Holder {
        private static final RtSemanticGateReport REPORT = evaluate(
                RtRendererPublicApiProbe.probeProduction(),
                RtSnapshotCapabilityMatrix.captureFirstG6());
    }

    private static final class ProductionHolder {
        private static final RtSemanticGateReport REPORT = evaluate(
                RtRendererPublicApiProbe.probeProduction(),
                RtSnapshotCapabilityMatrix.captureFirstG6());
    }
}
