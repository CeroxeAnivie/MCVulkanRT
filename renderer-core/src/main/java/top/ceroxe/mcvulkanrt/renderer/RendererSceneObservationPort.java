package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.List;
import java.util.Set;

/** Commands that mutate renderer-owned terrain or dynamic-scene state. */
public interface RendererSceneObservationPort {
    void onObservedDynamicScene(DynamicRenderScene dynamicScene);
    void onObservedDynamicFrameCollectionStart();
    void onObservedDynamicFrameCollectionEnd();
    void onObservedDynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive);
    void onObservedDynamicModelObservation(DynamicRenderScene.DynamicModelObservation observation);
    void onObservedDynamicParticle(DynamicRenderScene.BillboardParticle particle);
    void onObservedDynamicBeam(DynamicRenderScene.Beam beam);
    void onObservedDynamicBlockDecal(DynamicRenderScene.BlockDecal decal);
    void onObservedDynamicWeatherColumn(DynamicRenderScene.WeatherColumn column);
    void onObservedDynamicCelestialBody(DynamicRenderScene.CelestialBody body);
    void onObservedDynamicLight(DynamicRenderScene.SceneLight light);
    void onObservedDynamicEnvironmentState(DynamicRenderScene.EnvironmentState state);
    void onObservedDynamicSceneClear();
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
}
