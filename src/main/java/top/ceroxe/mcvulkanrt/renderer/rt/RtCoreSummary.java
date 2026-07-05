package top.ceroxe.mcvulkanrt.renderer.rt;

public record RtCoreSummary(
        RtCoreState state,
        long acceptedCapabilities,
        long acceptedFrameUpdates,
        long observedMeshSections,
        long observedRemovedSections,
        long lastMeshBatchBytes,
        long totalMeshBatchBytes
) {
    public String asLogFragment() {
        return "rtCoreState=" + state
                + ", rtCapabilities=" + acceptedCapabilities
                + ", rtFrameUpdates=" + acceptedFrameUpdates
                + ", rtMeshSections=" + observedMeshSections
                + ", rtRemovedSections=" + observedRemovedSections
                + ", rtLastMeshBatchBytes=" + lastMeshBatchBytes
                + ", rtTotalMeshBatchBytes=" + totalMeshBatchBytes;
    }
}
