package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Stable failure identity shared by logs, JFR and smoke analysis. */
public enum RtTransientFailureCode {
    NONE,
    WRONG_THREAD,
    INVALID_TRANSITION,
    REENTRANT_FRAME,
    FRAME_NOT_OPEN,
    INVALID_AMOUNT,
    ENVIRONMENT_CAUSALITY,
    BUDGET_OVERFLOW,
    COUNTER_EXHAUSTED,
    CLOSED_OWNER_ACCESS,
    REVISION_EXHAUSTED,
    EXTERNAL_FAILURE
}
