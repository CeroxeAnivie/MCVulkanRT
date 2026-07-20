package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererFrameEndCoordinator;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;

import java.util.Objects;

/** Minecraft-specific policy supplied to the generic frame-end executor. */
final class RendererFrameEndPolicy implements RendererFrameEndCoordinator.Hooks {
    private final RendererCapabilityLifecycle capabilityLifecycle;
    private final RendererUpdateLoop updateLoop;
    private final RendererPresentationOwnership presentationOwnership;
    private final RendererForegroundCoordinator foreground;
    private final RendererRuntimeDiagnostics diagnostics;
    private final RtCore rtCore;

    RendererFrameEndPolicy(
            RendererCapabilityLifecycle capabilityLifecycle,
            RendererUpdateLoop updateLoop,
            RendererPresentationOwnership presentationOwnership,
            RendererForegroundCoordinator foreground,
            RendererRuntimeDiagnostics diagnostics,
            RtCore rtCore
    ) {
        this.capabilityLifecycle = Objects.requireNonNull(capabilityLifecycle, "capabilityLifecycle");
        this.updateLoop = Objects.requireNonNull(updateLoop, "updateLoop");
        this.presentationOwnership = Objects.requireNonNull(presentationOwnership, "presentationOwnership");
        this.foreground = Objects.requireNonNull(foreground, "foreground");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.rtCore = Objects.requireNonNull(rtCore, "rtCore");
    }

    @Override public void consumePendingCapability() { capabilityLifecycle.consumePendingOnRenderThread(); }
    @Override public RendererFrameUpdate drainFrameUpdate() {
        return updateLoop.drainFrameUpdates(!presentationOwnership.hasCommittedFrame());
    }
    @Override public void observeUpdateStages(RendererFrameUpdate update) { foreground.observeUpdateStages(update); }
    @Override public void publishBootstrapGeneration(RendererFrameUpdate update) {
        foreground.publishBootstrapGeneration(update);
    }
    @Override public void observeRejectedFrameUpdate() { diagnostics.observeRejectedFrameUpdate(); }
    @Override public void rememberSubmittedUpdate(RendererFrameUpdate update) {
        foreground.rememberSubmittedFrameUpdate(update);
    }
    @Override public boolean shouldLogRtCoreFrameUpdate(RendererFrameUpdate update) {
        return diagnostics.shouldLogRtCoreFrameUpdate(update);
    }
    @Override public RendererFrameUpdate maybeSubmitRtMeshBackfill(RendererFrameUpdate update) {
        return foreground.maybeSubmitRtMeshBackfill(update);
    }
    @Override public void logRtCoreUpdate() {
        MCVulkanRT.LOGGER.info(
                "rtcore frame update accepted: state={}, {}, {}",
                rtCore.state(),
                rtCore.sceneReadiness().asLogFragment(),
                rtCore.runtimeActivity().asLogFragment()
        );
    }
    @Override public long nextObservedFrameEnd() { return diagnostics.nextObservedFrameEnd(); }
    @Override public void runFrameEndDiagnostics(long frameEnds) {
        diagnostics.runFrameEndDiagnostics(frameEnds);
    }
    @Override public void finishFrameEnd(long frameEnds, long totalNanos) {
        diagnostics.finishFrameEnd(frameEnds, totalNanos);
    }
}
