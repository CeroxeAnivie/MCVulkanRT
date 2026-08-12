package top.ceroxe.mcvulkanrt.integration.capture;

/** Bounded inventory of Minecraft render sources crossing the capture-first boundary. */
public enum RtMinecraftContentSource {
    TERRAIN,
    FEATURE_MODEL,
    FEATURE_BLOCK_MODEL,
    FEATURE_ITEM,
    FEATURE_CUSTOM,
    FEATURE_TEXT,
    PARTICLE,
    FLUID,
    FIRE,
    SHADOW,
    OUTLINE,
    NAME_TAG,
    MOVING_BLOCK,
    BREAKING_DECAL,
    LEASH,
    SKY,
    CLOUD,
    WEATHER,
    WORLD_BORDER,
    DEBUG_GIZMO,
    UNKNOWN
}
