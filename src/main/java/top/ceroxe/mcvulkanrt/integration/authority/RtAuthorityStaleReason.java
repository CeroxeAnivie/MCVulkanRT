package top.ceroxe.mcvulkanrt.integration.authority;

/** Stable G3 classification for an ordered event that no longer matches live authority. */
enum RtAuthorityStaleReason {
    NONE,
    NON_MONOTONIC_SEQUENCE,
    INACTIVE_LEVEL,
    ENTITY_TRACKING_END_MISMATCH,
    ENTITY_SECTION_MISMATCH,
    BLOCK_ENTITY_WITHOUT_CHUNK
}
