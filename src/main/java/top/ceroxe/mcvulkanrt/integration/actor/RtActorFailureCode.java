package top.ceroxe.mcvulkanrt.integration.actor;

/** Stable G11 actor-state failure codes used by logs, JFR and host gates. */
public enum RtActorFailureCode {
    NONE,
    INVALID_TRANSITION,
    WRONG_THREAD,
    REENTRANT_FRAME,
    FRAME_NOT_OPEN,
    INVALID_INPUT,
    RESOURCE_GENERATION_MISMATCH,
    ASSET_IDENTITY_CONFLICT,
    CAPACITY_EXHAUSTED,
    REVISION_EXHAUSTED,
    CLOSED_OWNER_ACCESS,
    EXTERNAL_FAILURE
}
