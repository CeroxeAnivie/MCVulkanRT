package top.ceroxe.mcvulkanrt.integration.asset;

/** Stable terminal outcomes for admission, semantic blockers, stale work and ownership faults. */
public enum RtAssetBuildStatus {
    BUILT,
    EMPTY,
    STALE,
    BACKPRESSURE,
    COALESCED,
    BLOCKED_RESOURCE_GENERATION,
    BLOCKED_FLUID_ASSETS,
    BLOCKED_AMBIENT_OCCLUSION,
    BLOCKED_ANIMATION_CLOCK,
    BLOCKED_ORIGIN_PRECISION,
    INVALID_INPUT,
    FAILURE,
    CLOSED
}
