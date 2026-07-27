package top.ceroxe.mcvulkanrt.integration.snapshot;

/**
 * Live Minecraft read boundary. Every method is invoked synchronously on the G5 owner thread;
 * source objects and target handles are never passed to workers.
 */
public interface RtSnapshotSource {
    /**
     * Cheap client-thread semantic admission before the G5 pool and 18-cubed live copy. Sources
     * without a richer owner may conservatively require capture; correctness is still enforced by
     * the G7 compiler preflight.
     */
    default RtSectionCaptureAdmission preflightSection(
            long sectionKey,
            top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration assetResources
    ) {
        return RtSectionCaptureAdmission.CAPTURE_REQUIRED;
    }

    void captureSection(
            long sectionKey,
            top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration assetResources,
            RtSectionCaptureTarget target
    );

    RtEntitySnapshotData captureEntity(int entityId);

    RtBlockEntitySnapshotData captureBlockEntity(long blockPos);
}
