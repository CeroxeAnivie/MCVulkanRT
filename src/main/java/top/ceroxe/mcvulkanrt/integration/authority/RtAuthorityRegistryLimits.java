package top.ceroxe.mcvulkanrt.integration.authority;

/** Fixed G3 map bounds; package-private custom values exist only for fault tests. */
record RtAuthorityRegistryLimits(
        int chunks,
        int sections,
        int entities,
        int blockEntities
) {
    static final RtAuthorityRegistryLimits PRODUCTION = new RtAuthorityRegistryLimits(
            RtChunkMembershipIndex.MAX_RECORDS,
            RtSectionMembershipIndex.MAX_RECORDS,
            RtEntityMembershipIndex.MAX_RECORDS,
            RtBlockEntityMembershipIndex.MAX_RECORDS
    );

    RtAuthorityRegistryLimits {
        if (chunks <= 0 || sections <= 0 || entities <= 0 || blockEntities <= 0) {
            throw new IllegalArgumentException("all registry capacities must be positive");
        }
    }
}
