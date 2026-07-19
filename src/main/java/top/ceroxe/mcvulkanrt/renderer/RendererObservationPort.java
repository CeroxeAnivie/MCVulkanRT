package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.pipeline.RenderTarget;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.List;
import java.util.Set;

/**
 * Narrow command/query boundary used by Minecraft mixin observation hooks.
 *
 * <p>The bridge deliberately sees neither mutable scene ingress nor telemetry
 * owners. Each method is a renderer-level fact or command, so the renderer can
 * preserve ordering while independently evolving its internal ownership.</p>
 */
public interface RendererObservationPort {
    void onObservedLoadingScreenState(boolean loadingScreenActive);
    void onObservedFrameStart(boolean tick);
    void onObservedLoadingScreenHidden();
    void onObservedWorldChanged();
    void onObservedFrameEnd();
    void onObservedTerrainFramePreparation(int renderDistanceSections, boolean loadingScreenActive,
                                            Set<ChunkKey> pendingBridgeChunkKeys,
                                            Set<SectionKey> pendingBridgeSectionKeys);
    void onObservedRtBootstrapPump();
    void onObservedLevelFrameState(RendererFrameState frameState);
    void onObservedVisibleSections(List<SectionKey> visibleSectionKeys, List<SectionKey> drawableSectionKeys);
    default void onObservedVisibleSections(
            PackedSectionMembership visibleSections,
            PackedSectionMembership drawableSections
    ) {
        onObservedVisibleSections(visibleSections.orderedKeys(), drawableSections.orderedKeys());
    }
    void onObservedLevelRendererEnd(RenderTarget mainRenderTarget, boolean vanillaWorldFrameGraphExecuted);
    void onObservedVanillaLightmapState(VanillaLightmapState lightmapState);
    void onObservedDynamicScene(DynamicRenderScene dynamicScene);
    void onObservedDynamicFrameCollectionStart();
    void onObservedDynamicFrameCollectionEnd();
    void onObservedDynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive);
    void onObservedDynamicModelInstance(DynamicRenderScene.DynamicModelInstance instance);
    void onObservedDynamicParticle(DynamicRenderScene.BillboardParticle particle);
    void onObservedDynamicBeam(DynamicRenderScene.Beam beam);
    void onObservedDynamicBlockDecal(DynamicRenderScene.BlockDecal decal);
    void onObservedDynamicWeatherColumn(DynamicRenderScene.WeatherColumn column);
    void onObservedDynamicCelestialBody(DynamicRenderScene.CelestialBody body);
    void onObservedDynamicLight(DynamicRenderScene.SceneLight light);
    void onObservedDynamicEnvironmentState(DynamicRenderScene.EnvironmentState state);
    void onObservedDynamicSceneClear();
    void onObservedBridgeFrame(RtTakeoverBridgeTelemetry.Publication publication);

    void onObservedFrameThrottleState(String state);
    void onObservedGameLevelRenderStart();
    void onObservedGameLevelRenderEnd();
    void onObservedLevelRendererStart(boolean renderBlockOutline, boolean renderBlockEntities);
    void onObservedLevelRendererTelemetryEnd();

    void onForegroundSectionSnapshotReplacements(List<ChunkSnapshot> snapshots, Set<SectionKey> requestedSectionKeys);
    void onVisibleSectionKeys(Set<SectionKey> visibleSectionKeys);
    void onSectionDirtyWithNeighbors(int sectionX, int sectionY, int sectionZ);
    void onSectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                             int sectionMaxX, int sectionMaxY, int sectionMaxZ);
    void onBlockMutation(int blockX, int blockY, int blockZ, boolean changed);
    void onBlockMutationSectionSnapshot(SectionVoxelSnapshot snapshot);
    void onChunkPacketReplacement(int chunkX, int chunkZ);
    void onChunkUnload(int chunkX, int chunkZ);
    void onTerrainResidency(TerrainResidencySnapshot snapshot);

    boolean tryReplaceLevelRender(RenderTarget mainRenderTarget);
    boolean presentDeferredMinecraftVulkanFrame(RenderTarget mainRenderTarget);
    boolean retainRtOwnershipAfterBridgeFailure(RenderTarget mainRenderTarget, String failureStage);
    boolean renderReplacementOwnsWorldTail();
    boolean capturesDynamicWorldFacts();
    boolean hasCommittedTerrainChunk(int chunkX, int chunkZ);
    boolean hasCommittedRenderReplacementFrame();
    Set<SectionKey> rtSourcePreparationSectionKeys();
    Set<SectionKey> bootstrapForegroundSectionKeys();
    RendererUpdateLoop.BacklogSnapshot rendererBacklogSnapshot();
    boolean hasResidentChunkSource(ChunkKey chunkKey);
    boolean hasResidentSectionSources(Set<SectionKey> keys);
    Set<SectionKey> missingResidentSectionSources(Set<SectionKey> keys);
    Set<SectionKey> missingReusableForegroundSections(Set<SectionKey> keys);
    ForegroundReuseCoverage foregroundReuseCoverage(Set<SectionKey> keys);

    enum ForegroundReuseCoverage {
        NONE,
        RESIDENT_SOURCE,
        RETAINED_RENDERER_OUTPUT;

        public boolean reusable() {
            return this != NONE;
        }
    }
}
