package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncCause;

/** Stable terminal worker outcomes that require Vanilla source recreation. */
public enum McSectionCompileFailureKind {
    EXTRACTION_FAILED(McTerrainResyncCause.WORKER_FAILURE),
    COMPLETION_SINK_FAILED(McTerrainResyncCause.WORKER_FAILURE),
    COMPLETION_MAILBOX_OVERFLOW(McTerrainResyncCause.COMPLETION_MAILBOX_OVERFLOW);

    private final McTerrainResyncCause resyncCause;

    McSectionCompileFailureKind(McTerrainResyncCause resyncCause) {
        this.resyncCause = resyncCause;
    }

    public McTerrainResyncCause resyncCause() {
        return resyncCause;
    }
}
