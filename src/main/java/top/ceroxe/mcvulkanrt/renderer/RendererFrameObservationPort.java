package top.ceroxe.mcvulkanrt.renderer;

import com.mojang.blaze3d.pipeline.RenderTarget;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;

import java.util.List;
import java.util.Set;

/**
 * Frame-lifetime facts observed from Minecraft's render pipeline.
 *
 * <p>This boundary owns ordering only. It deliberately excludes scene mutation,
 * presentation commands, and renderer queries so a frame hook cannot acquire
 * unrelated renderer capabilities through the same reference.</p>
 */
public interface RendererFrameObservationPort {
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
    void onObservedBridgeFrame(RtTakeoverBridgeTelemetry.Publication publication);
    void onObservedFrameThrottleState(String state);
    void onObservedGameLevelRenderStart();
    void onObservedGameLevelRenderEnd();
    void onObservedLevelRendererStart(boolean renderBlockOutline, boolean renderBlockEntities);
    void onObservedLevelRendererTelemetryEnd();
}
