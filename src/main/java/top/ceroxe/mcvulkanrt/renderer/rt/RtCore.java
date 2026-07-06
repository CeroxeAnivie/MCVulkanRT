package top.ceroxe.mcvulkanrt.renderer.rt;

import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;

public interface RtCore extends AutoCloseable {
    void acceptCapability(VulkanRtCapabilityProbe.Result capability);

    void acceptFrameUpdate(RendererFrameUpdate update);

    RtFrameSnapshot latestFrameSnapshot();

    State state();

    Summary summary();

    @Override
    void close();

    enum State {
        WAITING_FOR_CAPABILITY,
        INITIALIZING_BACKEND,
        READY_FOR_SCENE_UPDATES,
        DISABLED_UNSUPPORTED,
        DISABLED_BACKEND_FAILURE,
        CLOSED
    }

    record Summary(
            State state,
            long acceptedCapabilities,
            long acceptedFrameUpdates,
            long observedMeshSections,
            long observedRemovedSections,
            long lastMeshBatchBytes,
            long totalMeshBatchBytes,
            String backendSummary
    ) {
        public Summary {
            backendSummary = backendSummary == null ? "" : backendSummary;
        }

        public String asLogFragment() {
            return "rtCoreState=" + state
                    + ", rtCapabilities=" + acceptedCapabilities
                    + ", rtFrameUpdates=" + acceptedFrameUpdates
                    + ", rtMeshSections=" + observedMeshSections
                    + ", rtRemovedSections=" + observedRemovedSections
                    + ", rtLastMeshBatchBytes=" + lastMeshBatchBytes
                    + ", rtTotalMeshBatchBytes=" + totalMeshBatchBytes
                    + (backendSummary.isBlank() ? "" : ", " + backendSummary);
        }
    }
}
