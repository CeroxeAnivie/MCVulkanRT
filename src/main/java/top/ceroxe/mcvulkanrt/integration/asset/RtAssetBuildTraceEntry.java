package top.ceroxe.mcvulkanrt.integration.asset;

/** One retained G7 terminal decision, keyed by immutable snapshot provenance. */
public record RtAssetBuildTraceEntry(
        long sequence,
        RtAssetBuildStatus status,
        long sectionKey,
        long levelEpoch,
        long recordGeneration,
        long captureTicket,
        long resourceGeneration,
        long assetGeneration,
        long reservedBytes,
        long durationNanos
) {
}
