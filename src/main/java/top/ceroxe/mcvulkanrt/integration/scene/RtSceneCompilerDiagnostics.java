package top.ceroxe.mcvulkanrt.integration.scene;

/** Snapshot of bounded compiler counters for logs, JFR adapters, and deterministic tests. */
public record RtSceneCompilerDiagnostics(
        long sceneRevision,
        long lastFrameSequence,
        int meshCount,
        int instanceCount,
        int materialCount,
        int textureCount,
        long residentBytes,
        long createdMeshes,
        long reusedMeshes,
        long replacedMeshes,
        long destroyedMeshes,
        long rejectedFrames,
        long trustedSectionReuses,
        long exactContentComparisons,
        long exactContentComparisonBytes,
        RtSceneFailureCode lastFailure
) {
}
