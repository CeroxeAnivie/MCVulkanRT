package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Stable result of the API-neutral transient preparation boundary. */
public enum RtTransientHostPreparationResult {
    READY,
    INVALID_FRAME,
    STALE_GENERATION,
    BLOCKED_TEXTURE
}
