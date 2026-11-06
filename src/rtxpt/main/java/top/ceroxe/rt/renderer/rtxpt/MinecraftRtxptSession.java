package top.ceroxe.rt.renderer.rtxpt;

import top.ceroxe.rt.renderer.api.Renderer;
import top.ceroxe.rt.renderer.api.RendererConfig;
import top.ceroxe.rt.renderer.api.interop.vulkan.D3D12SharedFrame;

/**
 * Version-pinned 7.0.5 package bridge. Reuses the existing external-present host without
 * constructing its Vulkan compositor. No renderer classes or native binaries are replaced.
 * All operations, including creation/retirement, belong to Minecraft's render thread.
 */
public final class MinecraftRtxptSession implements AutoCloseable {
    private final RtxptRenderer renderer;
    public MinecraftRtxptSession(RendererConfig config) { renderer = new RtxptRenderer(config, true); }
    public Renderer renderer() { return renderer; }
    public RtxptAccess host() { return renderer; }
    public RtxptDiagnosticAccess diagnostics() { return renderer; }
    public D3D12SharedFrame sharedFrame(long sequence) { return renderer.sharedFrame(sequence); }
    public void retireSharedFrames() { renderer.retireSharedFrames(); }
    /** Consumer must be drained first. Native close releases all shared frames and is idempotent. */
    @Override public void close() {
        // A failed submit can already have closed the provider. Retirement requires an open
        // session, whereas close handles both states and drains native work before releasing it.
        renderer.close();
    }
}
