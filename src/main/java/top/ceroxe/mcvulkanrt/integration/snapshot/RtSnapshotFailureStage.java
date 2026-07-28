package top.ceroxe.mcvulkanrt.integration.snapshot;

/**
 * Stable, allocation-free location code for a G5 refusal. Keep the order append-only because
 * primitive trace rings persist the ordinal while a candidate is running.
 */
public enum RtSnapshotFailureStage {
    NONE,
    AUTHORITY,
    RESOURCE_GENERATION,
    LEVEL,
    VOXEL_STATE,
    LIGHT,
    BIOME_TINT,
    MODEL_TINT,
    CHUNK_OWNER,
    BLOCK_ENTITY,
    POST_VALIDATION,
    FLUID_SURFACE
}
