package top.ceroxe.mcvulkanrt.integration.asset;

/** Cold-path G11 evidence for prepare, whole-reload success, rollback and activation. */
public record RtAssetResourceCatalogSnapshot(
        long activeGeneration,
        long pendingReloadToken,
        long pendingGeneration,
        long reloadsStarted,
        long reloadsPrepared,
        long reloadsSealed,
        long reloadsActivated,
        long reloadsAborted,
        long reloadFailures,
        boolean reloadPending,
        boolean candidatePrepared,
        boolean successSealed
) {
    public boolean gateFailed() {
        return reloadFailures != 0L;
    }
}
