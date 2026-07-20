package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.pipeline.RenderTarget;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverControlState;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererBootstrapCoordinator;
import top.ceroxe.mcvulkanrt.renderer.orchestration.transaction.RendererFrameEndCoordinator;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Orders immutable Minecraft observations across renderer-owned components.
 *
 * <p>This is an ingress coordinator only: it cannot answer queries or expose
 * mutable owners. Each observation is forwarded to the single domain owner
 * that may mutate the corresponding state.</p>
 */
final class RendererObservationController {
    private final SceneDatabase sceneDatabase;
    private final RendererUpdateLoop updateLoop;
    private final RendererForegroundCoordinator foreground;
    private final RendererPresentationController presentation;
    private final RendererRuntimeDiagnostics diagnostics;
    private final RtTakeoverControlState takeoverControl;
    private final RtTakeoverTelemetry takeoverTelemetry;
    private final RtCore rtCore;
    private final RendererFrameEndCoordinator frameEndCoordinator;
    private final RendererBootstrapCoordinator bootstrapCoordinator;

    RendererObservationController(
            SceneDatabase sceneDatabase,
            RendererUpdateLoop updateLoop,
            RendererForegroundCoordinator foreground,
            RendererPresentationController presentation,
            RendererRuntimeDiagnostics diagnostics,
            RtTakeoverControlState takeoverControl,
            RtTakeoverTelemetry takeoverTelemetry,
            RtCore rtCore,
            RendererFrameEndCoordinator frameEndCoordinator,
            RendererBootstrapCoordinator bootstrapCoordinator
    ) {
        this.sceneDatabase = Objects.requireNonNull(sceneDatabase, "sceneDatabase");
        this.updateLoop = Objects.requireNonNull(updateLoop, "updateLoop");
        this.foreground = Objects.requireNonNull(foreground, "foreground");
        this.presentation = Objects.requireNonNull(presentation, "presentation");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.takeoverControl = Objects.requireNonNull(takeoverControl, "takeoverControl");
        this.takeoverTelemetry = Objects.requireNonNull(takeoverTelemetry, "takeoverTelemetry");
        this.rtCore = Objects.requireNonNull(rtCore, "rtCore");
        this.frameEndCoordinator = Objects.requireNonNull(frameEndCoordinator, "frameEndCoordinator");
        this.bootstrapCoordinator = Objects.requireNonNull(bootstrapCoordinator, "bootstrapCoordinator");
    }

    void onWorldChanged() {
        foreground.resetWorld();
        presentation.resetWorld();
        diagnostics.resetWorld();
        takeoverControl.resetForWorld(rtCore.runtimeActivity().frameDispatches());
        updateLoop.resetWorldState();
        sceneDatabase.clear();
        sceneDatabase.requestFullResync();
        rtCore.acceptViewState(RendererViewState.allResident());
    }

    void onFrameStart(boolean tick) { diagnostics.observeFrameStart(tick); }
    void onBridgeFrame(RtTakeoverBridgeTelemetry.Publication publication) {
        presentation.observeBridgeFrame(publication);
    }
    void onLoadingScreenState(boolean loading) { takeoverTelemetry.observeLoadingScreen(loading); }
    void onLoadingScreenHidden() {
        takeoverTelemetry.observeLoadingHidden(presentation::admissionSummary);
    }
    void onLevelFrameState(RendererFrameState frameState) {
        if (frameState != null && frameState.valid()) {
            takeoverTelemetry.observeStage(
                    RtTakeoverTelemetry.Stage.FIRST_FRAME_STATE,
                    "frameSequence=" + frameState.sequence()
                            + ", camera=(" + frameState.cameraX() + ',' + frameState.cameraY()
                            + ',' + frameState.cameraZ() + ')'
            );
        }
        updateLoop.updateFrameState(frameState);
    }

    void onDynamicScene(DynamicRenderScene scene) { updateLoop.submitDynamicScene(scene); }
    void onDynamicFrameCollectionStart() { updateLoop.beginDynamicFrameCollection(); }
    void onDynamicFrameCollectionEnd() { updateLoop.endDynamicFrameCollection(); }
    void onDynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive) {
        updateLoop.submitDynamicPrimitive(primitive);
    }
    void onDynamicModelObservation(DynamicRenderScene.DynamicModelObservation observation) {
        updateLoop.submitDynamicModelObservation(observation);
    }
    void onDynamicParticle(DynamicRenderScene.BillboardParticle particle) {
        updateLoop.submitDynamicParticle(particle);
    }
    void onDynamicBeam(DynamicRenderScene.Beam beam) { updateLoop.submitDynamicBeam(beam); }
    void onDynamicBlockDecal(DynamicRenderScene.BlockDecal decal) {
        updateLoop.submitDynamicBlockDecal(decal);
    }
    void onDynamicWeatherColumn(DynamicRenderScene.WeatherColumn column) {
        updateLoop.submitDynamicWeatherColumn(column);
    }
    void onDynamicCelestialBody(DynamicRenderScene.CelestialBody body) {
        updateLoop.submitDynamicCelestialBody(body);
    }
    void onDynamicLight(DynamicRenderScene.SceneLight light) { updateLoop.submitDynamicLight(light); }
    void onDynamicEnvironmentState(DynamicRenderScene.EnvironmentState state) {
        updateLoop.submitDynamicEnvironmentState(state);
    }
    void onDynamicSceneClear() { updateLoop.clearDynamicScene(); }
    void onVanillaLightmapState(VanillaLightmapState state) { updateLoop.updateVanillaLightmapState(state); }

    void onLevelRendererEnd(RenderTarget target, boolean vanillaWorldFrameGraphExecuted) {
        diagnostics.observeLevelRendererTarget(target);
        presentation.observePostVanillaPresentation(vanillaWorldFrameGraphExecuted);
    }
    void onFrameEnd() { frameEndCoordinator.execute(); }
    void onTerrainFramePreparation(
            int renderDistanceSections,
            boolean loading,
            Set<ChunkKey> pendingChunks,
            Set<SectionKey> pendingSections
    ) {
        bootstrapCoordinator.prepareTerrainFrame(
                renderDistanceSections, loading, pendingChunks, pendingSections
        );
    }
    void onRtBootstrapPump() { bootstrapCoordinator.pump(); }
    void onVisibleSections(List<SectionKey> visible, List<SectionKey> drawable) {
        foreground.observeVisibleSections(visible, drawable);
    }
    void onVisibleSections(PackedSectionMembership visible, PackedSectionMembership drawable) {
        foreground.observeVisibleSections(visible, drawable);
    }
    void onTerrainResidency(TerrainResidencySnapshot snapshot) { foreground.observeTerrainResidency(snapshot); }
}
