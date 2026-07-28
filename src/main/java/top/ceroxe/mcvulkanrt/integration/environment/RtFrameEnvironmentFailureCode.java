package top.ceroxe.mcvulkanrt.integration.environment;

/** Stable failure identity for the host-owned G11 frame-environment gate. */
public enum RtFrameEnvironmentFailureCode {
    NONE,
    INVALID_TRANSITION,
    WRONG_THREAD,
    REENTRANT_CAPTURE,
    INVALID_COMPONENT,
    INCOMPLETE_CAPTURE,
    REVISION_EXHAUSTED,
    EXTERNAL_FAILURE,
    CLOSED_OWNER_ACCESS
}
