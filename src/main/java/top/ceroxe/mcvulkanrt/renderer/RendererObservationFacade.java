package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.pipeline.RenderTarget;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtSuccessorWorkLedger;
import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort.ForegroundReuseCoverage;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldPublication;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Allocation-free adapter that keeps renderer implementation owners behind
 * the renderer's narrow platform ports. It intentionally owns no mutable state.
 */
public final class RendererObservationFacade implements RendererFrameObservationPort,
        RendererSceneObservationPort, RendererPresentationPort, RendererQueryPort {
    private final RendererCore core;

    public RendererObservationFacade(RendererCore core) {
        this.core = Objects.requireNonNull(core, "core");
    }

    @Override public void onObservedLoadingScreenState(boolean value) { core.onObservedLoadingScreenState(value); }
    @Override public void onWorldPublication(RendererWorldPublication publication) { core.onWorldPublication(publication); }
    @Override public void onObservedFrameStart(boolean value) { core.onObservedFrameStart(value); }
    @Override public void onObservedLoadingScreenHidden() { core.onObservedLoadingScreenHidden(); }
    @Override public void onObservedWorldChanged() { core.onObservedWorldChanged(); }
    @Override public void onObservedFrameEnd() { core.onObservedFrameEnd(); }
    @Override public void onObservedTerrainFramePreparation(int distance, boolean loading, Set<ChunkKey> chunks, Set<SectionKey> sections) { core.onObservedTerrainFramePreparation(distance, loading, chunks, sections); }
    @Override public void onObservedRtBootstrapPump() { core.onObservedRtBootstrapPump(); }
    @Override public void onObservedLevelFrameState(RendererFrameState state) { core.onObservedLevelFrameState(state); }
    @Override public void onObservedVisibleSections(List<SectionKey> visible, List<SectionKey> drawable) { core.onObservedVisibleSections(visible, drawable); }
    @Override public void onObservedVisibleSections(PackedSectionMembership visible, PackedSectionMembership drawable) { core.onObservedVisibleSections(visible, drawable); }
    @Override public void onObservedLevelRendererEnd(RenderTarget target, boolean vanillaExecuted) { core.onObservedLevelRendererEnd(target, vanillaExecuted); }
    @Override public void onObservedLightmapPayload(LightmapPayload payload) { core.onObservedLightmapPayload(payload); }
    @Override public void onObservedDynamicScene(DynamicRenderScene scene) { core.onObservedDynamicScene(scene); }
    @Override public void onObservedDynamicFrameCollectionStart() { core.onObservedDynamicFrameCollectionStart(); }
    @Override public void onObservedDynamicFrameCollectionEnd() { core.onObservedDynamicFrameCollectionEnd(); }
    @Override public void onObservedDynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive) { core.onObservedDynamicPrimitive(primitive); }
    @Override public void onObservedDynamicModelObservation(DynamicRenderScene.DynamicModelObservation observation) { core.onObservedDynamicModelObservation(observation); }
    @Override public void onObservedDynamicParticle(DynamicRenderScene.BillboardParticle particle) { core.onObservedDynamicParticle(particle); }
    @Override public void onObservedDynamicBeam(DynamicRenderScene.Beam beam) { core.onObservedDynamicBeam(beam); }
    @Override public void onObservedDynamicBlockDecal(DynamicRenderScene.BlockDecal decal) { core.onObservedDynamicBlockDecal(decal); }
    @Override public void onObservedDynamicWeatherColumn(DynamicRenderScene.WeatherColumn column) { core.onObservedDynamicWeatherColumn(column); }
    @Override public void onObservedDynamicCelestialBody(DynamicRenderScene.CelestialBody body) { core.onObservedDynamicCelestialBody(body); }
    @Override public void onObservedDynamicLight(DynamicRenderScene.SceneLight light) { core.onObservedDynamicLight(light); }
    @Override public void onObservedDynamicEnvironmentState(DynamicRenderScene.EnvironmentState state) { core.onObservedDynamicEnvironmentState(state); }
    @Override public void onObservedDynamicSceneClear() { core.onObservedDynamicSceneClear(); }
    @Override public void onObservedBridgeFrame(RtTakeoverBridgeTelemetry.Publication publication) { core.onObservedBridgeFrame(publication); }
    @Override public void onObservedFrameThrottleState(String state) { core.telemetry().onFrameThrottleState(state); }
    @Override public void onObservedGameLevelRenderStart() { core.telemetry().onGameLevelRenderStart(); }
    @Override public void onObservedGameLevelRenderEnd() { core.telemetry().onGameLevelRenderEnd(); }
    @Override public void onObservedLevelRendererStart(boolean outline, boolean entities) { core.telemetry().onLevelRendererStart(outline, entities); }
    @Override public void onObservedLevelRendererTelemetryEnd() { core.telemetry().onLevelRendererEnd(); }
    @Override public boolean tryReplaceLevelRender(RenderTarget target) { return core.tryReplaceLevelRender(target); }
    @Override public boolean presentDeferredMinecraftVulkanFrame(RenderTarget target) { return core.presentDeferredMinecraftVulkanFrame(target); }
    @Override public boolean retainRtOwnershipAfterBridgeFailure(RenderTarget target, String stage) { return core.retainRtOwnershipAfterBridgeFailure(target, stage); }
    @Override public boolean renderReplacementOwnsWorldTail() { return core.renderReplacementOwnsWorldTail(); }
    @Override public boolean capturesDynamicWorldFacts() { return core.capturesDynamicWorldFacts(); }
    @Override public boolean hasCommittedTerrainChunk(int x, int z) { return core.hasCommittedTerrainChunk(x, z); }
    @Override public boolean hasCommittedRenderReplacementFrame() { return core.hasCommittedRenderReplacementFrame(); }
    @Override public Set<SectionKey> rtSourcePreparationSectionKeys() { return core.rtSourcePreparationSectionKeys(); }
    @Override public Set<SectionKey> bootstrapForegroundSectionKeys() { return core.bootstrapForegroundSectionKeys(); }
    @Override public RendererUpdateLoop.BacklogSnapshot rendererBacklogSnapshot() { return core.rendererBacklogSnapshot(); }
    @Override public boolean hasResidentChunkSource(ChunkKey key) { return core.hasResidentChunkSource(key); }
    @Override public boolean hasResidentSectionSources(Set<SectionKey> keys) { return core.hasResidentSectionSources(keys); }
    @Override public Set<SectionKey> missingResidentSectionSources(Set<SectionKey> keys) { return core.missingResidentSectionSources(keys); }
    @Override public Set<SectionKey> missingReusableForegroundSections(Set<SectionKey> keys) { return core.missingReusableForegroundSections(keys); }
    @Override public ForegroundReuseCoverage foregroundReuseCoverage(Set<SectionKey> keys) {
        return switch (core.foregroundReuseCoverage(keys)) {
            case NONE -> ForegroundReuseCoverage.NONE;
            case RESIDENT_SOURCE -> ForegroundReuseCoverage.RESIDENT_SOURCE;
            case RETAINED_RENDERER_OUTPUT -> ForegroundReuseCoverage.RETAINED_RENDERER_OUTPUT;
        };
    }
    @Override public RtSuccessorWorkLedger successorWorkLedger() { return core.successorWorkLedger(); }
}
