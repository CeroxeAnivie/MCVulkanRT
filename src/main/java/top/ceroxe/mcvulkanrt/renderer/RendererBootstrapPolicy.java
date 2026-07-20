package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererBootstrapCoordinator;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;

import java.util.Objects;
import java.util.Set;

/** Minecraft loading/frustum policy supplied to the bounded bootstrap executor. */
final class RendererBootstrapPolicy implements RendererBootstrapCoordinator.Hooks {
    private final RendererUpdateLoop updateLoop;
    private final RendererPresentationOwnership presentationOwnership;
    private final RendererForegroundCoordinator foreground;
    private final RtTakeoverTelemetry takeoverTelemetry;
    private final RtCore rtCore;

    RendererBootstrapPolicy(
            RendererUpdateLoop updateLoop,
            RendererPresentationOwnership presentationOwnership,
            RendererForegroundCoordinator foreground,
            RtTakeoverTelemetry takeoverTelemetry,
            RtCore rtCore
    ) {
        this.updateLoop = Objects.requireNonNull(updateLoop, "updateLoop");
        this.presentationOwnership = Objects.requireNonNull(presentationOwnership, "presentationOwnership");
        this.foreground = Objects.requireNonNull(foreground, "foreground");
        this.takeoverTelemetry = Objects.requireNonNull(takeoverTelemetry, "takeoverTelemetry");
        this.rtCore = Objects.requireNonNull(rtCore, "rtCore");
    }

    @Override public void updatePendingBridgeChunkKeys(Set<ChunkKey> keys) {
        updateLoop.updatePendingBridgeChunkKeys(keys);
    }
    @Override public RendererFrameState latestFrameState() { return updateLoop.latestFrameState(); }
    @Override public void updateForegroundSectionKeys(Set<SectionKey> keys) {
        updateLoop.updateForegroundSectionKeys(keys);
    }
    @Override public Set<SectionKey> snapshotPendingTerrainSectionKeys() {
        return updateLoop.snapshotPendingTerrainSectionKeys();
    }
    @Override public boolean hasCommittedReplacementFrame() {
        return presentationOwnership.hasCommittedFrame();
    }
    @Override public void observeTerrainPreparation(
            boolean loading,
            Set<ChunkKey> pendingChunks,
            Set<SectionKey> pendingSections
    ) {
        takeoverTelemetry.observeStage(
                RtTakeoverTelemetry.Stage.FIRST_TERRAIN_PREPARE,
                "loading=" + loading + ", pendingChunks=" + pendingChunks.size()
                        + ", pendingSections=" + pendingSections.size()
        );
    }
    @Override public void observeBridgeTerrainBacklog(
            RendererFrameState frameState,
            int renderDistanceSections,
            Set<ChunkKey> pendingChunks,
            Set<SectionKey> pendingSections
    ) {
        foreground.observeBridgeTerrainBacklog(
                frameState, renderDistanceSections, pendingChunks, pendingSections
        );
    }
    @Override public boolean bootstrapTerrainPreparationRequired() {
        return !presentationOwnership.hasCommittedFrame();
    }
    @Override public void observeLoadingFrame(
            RendererFrameState frameState,
            SectionMeshCache ignoredMeshCache,
            int renderDistanceSections,
            boolean loading,
            Set<SectionKey> pendingTerrainSections
    ) {
        foreground.observeLoadingFrame(
                frameState, renderDistanceSections, loading, pendingTerrainSections
        );
    }
    @Override public void publishForegroundEpoch() { foreground.publishForegroundEpochTelemetry(); }
    @Override public Set<SectionKey> bootstrapPrioritySectionKeys() {
        return foreground.bootstrapPrioritySectionKeys();
    }
    @Override public boolean bootstrapPumpRequired() {
        return RendererPresentationPolicy.renderReplacementEnabled()
                && !presentationOwnership.hasCommittedFrame();
    }
    @Override public void logBootstrapPump(RendererFrameUpdate update) {
        RtTakeoverTimeline.logEdgeOnce(
                "bootstrapPump:" + update.frameState().sequence()
                        + ':' + update.commitPlan().sectionMeshCount()
                        + ':' + update.backlogSnapshot().completedCpuBuildsWaiting(),
                "bootstrapPump",
                "frameSequence=" + update.frameState().sequence()
                        + ", sectionMeshes=" + update.commitPlan().sectionMeshCount()
                        + ", pendingCpuBuilds=" + update.backlogSnapshot().pendingCpuBuilds()
                        + ", completedCpuBuildsWaiting=" + update.backlogSnapshot().completedCpuBuildsWaiting()
        );
    }
    @Override public void observeUpdateStages(RendererFrameUpdate update) { foreground.observeUpdateStages(update); }
    @Override public void publishBootstrapGeneration(RendererFrameUpdate update) {
        foreground.publishBootstrapGeneration(update);
    }
    @Override public void rememberSubmittedUpdate(RendererFrameUpdate update) {
        foreground.rememberSubmittedFrameUpdate(update);
    }
    @Override public void maybeSubmitRtMeshBackfill(RendererFrameUpdate update) {
        foreground.maybeSubmitRtMeshBackfill(update);
    }
    @Override public void acceptRtAuthoritativeBuildView() { foreground.acceptRtAuthoritativeBuildView(); }
    @Override public void observeRtTrace() {
        takeoverTelemetry.observeTrace(rtCore.runtimeActivity().frameDispatches());
    }
}
