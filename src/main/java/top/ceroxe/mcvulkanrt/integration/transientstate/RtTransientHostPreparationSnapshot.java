package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold-path evidence that frame-primitive inputs are complete and Oracle-validated. */
public record RtTransientHostPreparationSnapshot(
        RtTransientHostPreparationResult lastResult,
        long hostPreparedKindMask,
        long framePrimitiveKindMask,
        long failureKindMask,
        RtTransientFailureSite failureSite,
        int preparedPayloads,
        int preparedQuads,
        int preparedVertices,
        long preparedBytes,
        long retainedBytes,
        long oracleFingerprint,
        long attempts,
        long successes,
        long failures
) {
}
