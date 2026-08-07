package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Immutable moving-block ownership identity and its contiguous final-quad range. */
public record RtMovingBlockPayloadSnapshot(
        RtMovingBlockOwnerKind ownerKind,
        long ownerKey,
        long blockPosition,
        long seedPosition,
        int blockStateId,
        float[] transform,
        int firstQuad,
        int quadCount
) {
    public RtMovingBlockPayloadSnapshot {
        if (ownerKind == null || ownerKind == RtMovingBlockOwnerKind.UNKNOWN
                || ownerKey == Long.MIN_VALUE || blockStateId < 0
                || firstQuad < 0 || quadCount < 0) {
            throw new IllegalArgumentException("invalid moving-block payload range");
        }
        transform = transform.clone();
    }

    @Override public float[] transform() { return transform.clone(); }
}
