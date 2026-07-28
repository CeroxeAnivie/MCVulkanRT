package top.ceroxe.mcvulkanrt.integration.actor;

/** One synchronous actor-frame compile outcome; a non-ready status never carries partial assets. */
public record RtActorSceneCompileResult(
        RtActorSceneCompilerStatus status,
        long environmentRevision,
        RtActorMaterialCompiler.Status materialStatus,
        RtActorSceneDelta delta
) {
    public RtActorSceneCompileResult {
        if (status == null || environmentRevision < 0L) {
            throw new IllegalArgumentException("actor scene compile result identity is invalid");
        }
        if ((status == RtActorSceneCompilerStatus.READY
                || status == RtActorSceneCompilerStatus.NO_CHANGES) != (delta != null)) {
            throw new IllegalArgumentException("ready actor scene result must carry exactly one delta");
        }
        if (status != RtActorSceneCompilerStatus.READY
                && status != RtActorSceneCompilerStatus.NO_CHANGES && delta != null) {
            throw new IllegalArgumentException("non-ready actor scene result must not carry partial assets");
        }
    }

    public boolean ready() {
        return status == RtActorSceneCompilerStatus.READY
                || status == RtActorSceneCompilerStatus.NO_CHANGES;
    }
}
