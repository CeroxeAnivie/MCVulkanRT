package top.ceroxe.mcvulkanrt.integration.actor;

/** Stable G11 actor-scene result identity for logs, JFR and camera admission. */
public enum RtActorSceneCompilerStatus {
    READY,
    NO_CHANGES,
    PENDING_ACCEPTANCE,
    PENDING_MATERIAL,
    BLOCKED_MATERIAL,
    /** Retained for diagnostic compatibility; 0.5.2 no longer emits this blocker. */
    BLOCKED_CARDINAL_LIGHTING,
    BLOCKED_DECAL_TRANSFORM,
    BLOCKED_OUTLINE,
    CAPACITY_EXHAUSTED,
    INVALID_GEOMETRY,
    STALE_GENERATION,
    CLOSED
}
