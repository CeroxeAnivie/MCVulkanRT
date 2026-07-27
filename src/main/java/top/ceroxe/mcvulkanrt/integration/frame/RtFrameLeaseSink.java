package top.ceroxe.mcvulkanrt.integration.frame;

import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;

/** Downstream ownership boundary for one G9-validated completed frame lease. */
@FunctionalInterface
public interface RtFrameLeaseSink {
    /**
     * Attempts to take exclusive ownership of {@code lease}.
     *
     * @return {@code true} only when the sink now owns the lease and every terminal path
     *         will release/close it; {@code false} leaves ownership with the caller
     */
    boolean accept(GpuFrameLease lease);

    static RtFrameLeaseSink unavailable() {
        return ignored -> false;
    }
}
