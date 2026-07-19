package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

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

    /** Immutable section generation chain for diagnostic tooling. */
    RtCore.SectionGenerationState sectionDebugState(SectionKey key);

    /** Immutable entity generation chain for diagnostic tooling. */
    RtCore.DynamicEntityGenerationState entityDebugState(long entityId);

    /** Atomic descriptor-visible publication projection. */
    RtCore.ScenePublicationState publicationDebugState();

    /** Returns the bounded typed trace index entry for one production submission trace id. */
    RendererCausalityTrace causalityTrace(long traceId);
}
