package top.ceroxe.mcvulkanrt.renderer.rt;

import top.ceroxe.mcvulkanrt.diagnostics.VulkanRtCapabilityProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameUpdate;

public interface RtCore extends AutoCloseable {
    void acceptCapability(VulkanRtCapabilityProbe.Result capability);

    void acceptFrameUpdate(RendererFrameUpdate update);

    RtCoreState state();

    RtCoreSummary summary();

    @Override
    void close();
}
