package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Stable G12 transient mapping outcome used by the scene gate and diagnostics. */
public enum RtTransientSceneCompilerStatus {
    READY,
    NO_CHANGES,
    PENDING_ACCEPTANCE,
    PENDING_TEXTURE,
    BLOCKED_TEXTURE,
    BLOCKED_FEATURE,
    INVALID_FRAME,
    STALE_GENERATION,
    CLOSED
}
