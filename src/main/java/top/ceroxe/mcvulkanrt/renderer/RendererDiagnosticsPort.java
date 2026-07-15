package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;

/**
 * Read-only renderer diagnostic boundary.
 *
 * <p>Mixin, smoke and overlay consumers need a coherent observation point, not
 * access to mutable scene, runtime or presentation owners. Implementations
 * publish only immutable snapshots so diagnostics cannot alter the render path
 * while it is being investigated.</p>
 */
public interface RendererDiagnosticsPort {
    RendererDiagnosticSnapshot diagnosticsSnapshot();

    /** Returns the diagnostic readback frame without exposing mutable RT ownership. */
    RtFrameSnapshot latestRtFrameSnapshot();
}
