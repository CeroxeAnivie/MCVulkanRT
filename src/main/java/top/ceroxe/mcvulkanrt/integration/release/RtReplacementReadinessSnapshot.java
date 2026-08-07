package top.ceroxe.mcvulkanrt.integration.release;

import java.util.Objects;

/** Immutable G12 initial-cutover evidence; normal post-cutover world updates do not unlatch it. */
public record RtReplacementReadinessSnapshot(
        long observations,
        long levelTransitions,
        long latchCount,
        long unlatchCount,
        long quiescentObservations,
        int maximumStaticPipelineDebt,
        int maximumResidencyDebt,
        long levelEpoch,
        long minimumSceneRevision,
        int consecutiveQuiescentObservations,
        int staticPipelineDebt,
        int residencyDebt,
        RtReplacementBlockReason blockReason,
        boolean latched,
        boolean gateFailed
) {
    public RtReplacementReadinessSnapshot {
        Objects.requireNonNull(blockReason, "blockReason");
    }

    public boolean ready() {
        return latched && !gateFailed && blockReason == RtReplacementBlockReason.NONE;
    }
}
