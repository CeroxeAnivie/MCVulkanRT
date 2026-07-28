package top.ceroxe.mcvulkanrt.integration.actor;

/** Stable G11 actor-scene result identity for logs, JFR and camera admission. */
public enum RtActorSceneCompilerStatus {
    READY,
    NO_CHANGES,
    PENDING_ACCEPTANCE,
    PENDING_MATERIAL,
    BLOCKED_MATERIAL,
    BLOCKED_CARDINAL_LIGHTING,
    BLOCKED_DECAL_TRANSFORM,
    BLOCKED_OUTLINE,
    CAPACITY_EXHAUSTED,
    INVALID_GEOMETRY,
    STALE_GENERATION,
    CLOSED
}
