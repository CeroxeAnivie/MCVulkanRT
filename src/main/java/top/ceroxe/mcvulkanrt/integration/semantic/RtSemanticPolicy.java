package top.ceroxe.mcvulkanrt.integration.semantic;

/** Compact immutable schema row shared by the closed feature inventory. */
record RtSemanticPolicy(
        RtGenericMapping mapping,
        RtUpdateGranularity granularity,
        RtSemanticCostClass costClass,
        long requiredCapabilities,
        long requiredSnapshotCapabilities
) {
}
