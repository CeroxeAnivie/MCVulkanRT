package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold-path fixed-size evidence for frame-primitive residency and publication ownership. */
public record RtFramePrimitiveCompilerSnapshot(
        long resourceGeneration,
        int activeMeshCount,
        long activeMeshBytes,
        int maximumActiveMeshCount,
        long maximumActiveMeshBytes,
        int movingMaterialCount,
        int submittedMovingHistoryCount,
        int offeredHistoryCount,
        boolean prepared,
        long activePublicationId,
        long nextPublicationId,
        boolean shadowMeshAccepted
) {
}
