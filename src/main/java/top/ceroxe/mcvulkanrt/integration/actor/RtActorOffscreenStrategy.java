package top.ceroxe.mcvulkanrt.integration.actor;

/** Explicit policy; neither policy permits a missing visible-list entry to retire membership. */
public enum RtActorOffscreenStrategy {
    ENTITY_TICK_COMMON_STATE_REDUCED_RATE,
    BLOCK_ENTITY_EVICT_AND_REBUILD
}
