package top.ceroxe.mcvulkanrt.integration.scene;

/** Immutable counters suitable for logs, JFR, and an external diagnostic query. */
public record RtDynamicSceneDiagnostics(
        long frameSequence,
        long dynamicSceneRevision,
        long topologyRevision,
        long materialRevision,
        int instanceCount,
        int materialCount,
        int textureCount,
        long acceptedFrames,
        long rejectedFrames,
        long instanceUpdates,
        long materialUpdates,
        long textureUpdates,
        long retiredInstances,
        long retiredMaterials,
        long retiredTextures,
        long idempotentFrames,
        RtDynamicSceneFailureCode lastFailure
) {
}
