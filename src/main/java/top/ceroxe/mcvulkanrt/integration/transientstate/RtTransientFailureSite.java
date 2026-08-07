package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Stable, allocation-free first-failure location for G11 transient diagnostics. */
public enum RtTransientFailureSite {
    NONE,
    OWNER_CONTROL,
    FRAME_CAMERA,
    FRAME_ENVIRONMENT,
    FRAME_RESOURCE_GENERATION,
    AGGREGATE_COUNT,
    PARTICLE_QUAD,
    WEATHER_COLUMN,
    WORLD_BORDER,
    ENTITY_FIRE,
    ENTITY_LEASH,
    ENTITY_SHADOW,
    MOVING_BLOCK,
    BLOCK_BREAKING,
    BLOCK_OUTLINE,
    ENTITY_OUTLINE,
    ENTITY_NAME_TAG,
    DEBUG_GIZMO,
    EXTERNAL_ADAPTER,
    OWNER_THREAD
}
