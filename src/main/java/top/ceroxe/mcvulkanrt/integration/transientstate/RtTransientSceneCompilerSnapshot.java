package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold-path, fixed-size evidence for G12 transient mapping and accepted ownership. */
public record RtTransientSceneCompilerSnapshot(
        RtTransientSceneCompilerStatus lastStatus,
        long resourceGeneration,
        long lastEnvironmentRevision,
        long lastEnvironmentLevelEpoch,
        long blockerKindMask,
        long framesOffered,
        long framesReady,
        long framesNoChanges,
        long framesPendingTexture,
        long framesBlocked,
        long meshUpserts,
        long instanceUpserts,
        long meshRemovals,
        long instanceRemovals,
        long acceptedBatches,
        boolean preparedBatch,
        boolean activeParticleMesh,
        boolean activeFireMesh,
        boolean activeWeatherMesh,
        boolean activeWorldBorderMesh,
        boolean activeLeashMesh,
        RtTransientHostPreparationSnapshot hostPreparation,
        RtFramePrimitiveCompilerSnapshot framePrimitives,
        boolean closed
) {
}
