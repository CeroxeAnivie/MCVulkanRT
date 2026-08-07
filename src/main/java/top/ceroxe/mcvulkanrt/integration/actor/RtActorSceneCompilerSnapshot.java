package top.ceroxe.mcvulkanrt.integration.actor;

/** Bounded G11 compiler evidence; counters distinguish semantic blockers from resource debt. */
public record RtActorSceneCompilerSnapshot(
        long resourceGeneration,
        int identityCount,
        int activeIdentityCount,
        int retainedObjectMaskOwnerCount,
        int pendingRetirements,
        long framesOffered,
        long framesReady,
        long framesUnchanged,
        long framesPendingMaterial,
        long framesBlocked,
        long meshUpserts,
        long instanceUpserts,
        long meshRemovals,
        long instanceRemovals,
        long transformOnlyUpdates,
        long lightOnlyUpdates,
        long uvOnlyUpdates,
        long outlineOnlyUpdates,
        long poseUpdates,
        long acceptedBatches,
        boolean preparedBatch,
        boolean closed,
        RtActorSceneCompilerStatus lastStatus,
        RtActorMaterialCompiler.Snapshot materials
) {
}
