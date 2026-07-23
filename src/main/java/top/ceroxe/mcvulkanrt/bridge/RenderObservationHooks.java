package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.joml.Matrix4fc;
import org.joml.Vector4fc;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameEnvironment;
import top.ceroxe.mcvulkanrt.renderer.api.TextureSamplingState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Stable, deliberately narrow Minecraft mixin surface.
 *
 * <p>This class owns no state and exposes no renderer mutation port. Each method is a one-hop
 * delegate into the package-private bridge runtime, whose state is partitioned among independently
 * tested owners. Explicit delegation prevents a new runtime helper from silently becoming public.</p>
 */
public final class RenderObservationHooks {
    private RenderObservationHooks() {
    }

    public static void frameStart(boolean tick) { RenderObservationRuntime.frameStart(tick); }
    public static void frameEnd() { RenderObservationRuntime.frameEnd(); }
    public static void frameThrottleState(Minecraft minecraft) {
        RenderObservationRuntime.frameThrottleState(minecraft);
    }
    public static void levelLoadingScreenHidden() { RenderObservationRuntime.levelLoadingScreenHidden(); }
    public static void levelLoadingScreenReady() { RenderObservationRuntime.levelLoadingScreenReady(); }
    public static void takeoverLifecycleEdge(String edge) {
        RenderObservationRuntime.takeoverLifecycleEdge(edge);
    }
    public static void worldChanged(ClientLevel level) { RenderObservationRuntime.worldChanged(level); }
    public static void clientLevelCleared() { RenderObservationRuntime.clientLevelCleared(); }
    public static void shutdownClient() { RenderObservationRuntime.shutdownClient(); }
    public static void textureAnimationsTick() { RenderObservationRuntime.textureAnimationsTick(); }
    public static void resourceReloadObserved(CompletableFuture<Void> reload) {
        RenderObservationRuntime.resourceReloadObserved(reload);
    }
    public static void applyCompletedResourceReloads() {
        RenderObservationRuntime.applyCompletedResourceReloads();
    }
    public static void vanillaWorldFrameGraphBegin() {
        RenderObservationRuntime.vanillaWorldFrameGraphBegin();
    }
    public static void vanillaWorldFrameGraphEnd() { RenderObservationRuntime.vanillaWorldFrameGraphEnd(); }
    public static void prepareRtTerrainFrame(int renderDistanceSections) {
        RenderObservationRuntime.prepareRtTerrainFrame(renderDistanceSections);
    }
    public static void pumpRtBootstrap() { RenderObservationRuntime.pumpRtBootstrap(); }
    public static void gameLevelRenderStart() { RenderObservationRuntime.gameLevelRenderStart(); }
    public static void gameLevelRenderEnd() { RenderObservationRuntime.gameLevelRenderEnd(); }
    public static void levelRendererStart(boolean renderBlockOutline, boolean renderBlockEntities) {
        RenderObservationRuntime.levelRendererStart(renderBlockOutline, renderBlockEntities);
    }
    public static void levelRendererFrameState(
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix,
            int targetWidth,
            int targetHeight,
            RendererFrameEnvironment frameEnvironment,
            boolean renderBlockOutline,
            boolean renderBlockEntities,
            TextureSamplingState textureSampling
    ) {
        RenderObservationRuntime.levelRendererFrameState(
                cameraRenderState, levelModelViewMatrix, targetWidth, targetHeight, frameEnvironment,
                renderBlockOutline, renderBlockEntities, textureSampling
        );
    }
    public static String visibleSections(
            Iterable<SectionRenderDispatcher.RenderSection> visibleSections
    ) {
        return RenderObservationRuntime.visibleSections(visibleSections);
    }
    public static void compiledSectionMeshProduced(
            SectionPos sectionPos,
            RenderSectionRegion region,
            SectionCompiler.Results results,
            SectionRenderTrace liveTrace
    ) {
        RenderObservationRuntime.compiledSectionMeshProduced(sectionPos, region, results, liveTrace);
    }
    public static ImmutableSourceAdmission levelExtractorSectionUpdateSource(
            long sectionNode,
            BlockAndTintGetter region,
            boolean playerChanged
    ) {
        return switch (RenderObservationRuntime.levelExtractorSectionUpdateSource(
                sectionNode, region, playerChanged
        )) {
            case NOT_REQUIRED -> ImmutableSourceAdmission.NOT_REQUIRED;
            case ACCEPTED -> ImmutableSourceAdmission.ACCEPTED;
            case RETRY_REQUIRED -> ImmutableSourceAdmission.RETRY_REQUIRED;
        };
    }
    public static Set<SectionKey> immutableSourceTargetSectionKeys() {
        return RenderObservationRuntime.immutableSourceTargetSectionKeys();
    }
    public static void requestVisibleSectionsForImmutableSource(SectionUpdateTracker tracker) {
        RenderObservationRuntime.requestVisibleSectionsForImmutableSource(tracker);
    }
    public static void frustumVisibleSectionsPublished(
            Iterable<SectionRenderDispatcher.RenderSection> visibleSections
    ) {
        RenderObservationRuntime.frustumVisibleSectionsPublished(visibleSections);
    }
    public static void levelRendererEnd(RenderTarget target, boolean vanillaWorldFrameGraphExecuted) {
        RenderObservationRuntime.levelRendererEnd(target, vanillaWorldFrameGraphExecuted);
    }
    public static void lightmapRenderState(LightmapRenderState state) {
        RenderObservationRuntime.lightmapRenderState(state);
    }
    public static void skyRenderState(SkyRenderState state) { RenderObservationRuntime.skyRenderState(state); }
    public static RendererFrameEnvironment environmentRenderState(
            CameraRenderState cameraState,
            WeatherRenderState weatherState,
            int cloudColor,
            float cloudHeight,
            long gameTime,
            CloudStatus cloudStatus,
            int cloudRange,
            float partialTicks,
            Vector4fc fallbackFogColor,
            boolean skyVisible
    ) {
        return RenderObservationRuntime.environmentRenderState(
                cameraState, weatherState, cloudColor, cloudHeight, gameTime, cloudStatus,
                cloudRange, partialTicks, fallbackFogColor, skyVisible
        );
    }
    public static void dynamicFrameCollectionStart() {
        RenderObservationRuntime.dynamicFrameCollectionStart();
    }
    public static void dynamicFrameCollectionEnd() { RenderObservationRuntime.dynamicFrameCollectionEnd(); }
    public static void dynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive) {
        RenderObservationRuntime.dynamicPrimitive(primitive);
    }
    public static void dynamicModelObservation(DynamicRenderScene.DynamicModelObservation observation) {
        RenderObservationRuntime.dynamicModelObservation(observation);
    }
    public static void dynamicParticle(DynamicRenderScene.BillboardParticle particle) {
        RenderObservationRuntime.dynamicParticle(particle);
    }
    public static void dynamicBeam(DynamicRenderScene.Beam beam) {
        RenderObservationRuntime.dynamicBeam(beam);
    }
    public static void dynamicBlockDecal(DynamicRenderScene.BlockDecal decal) {
        RenderObservationRuntime.dynamicBlockDecal(decal);
    }
    public static boolean tryReplaceLevelRender(RenderTarget target) {
        return RenderObservationRuntime.tryReplaceLevelRender(target);
    }
    public static boolean tryReplaceLevelRenderBeforeVanillaWorldFrameGraph(RenderTarget target) {
        return RenderObservationRuntime.tryReplaceLevelRenderBeforeVanillaWorldFrameGraph(target);
    }
    public static WorldPassDecision decideWorldPassBeforeVanillaFrameGraph(RenderTarget target) {
        return switch (RenderObservationRuntime.decideWorldPassBeforeVanillaFrameGraph(target)) {
            case VANILLA -> WorldPassDecision.VANILLA;
            case RT_OWNED -> WorldPassDecision.RT_OWNED;
        };
    }
    public static boolean consumeRtOwnedWorldFrameGraph() {
        return RenderObservationRuntime.consumeRtOwnedWorldFrameGraph();
    }
    public static boolean renderReplacementOwnsWorldTail() {
        return RenderObservationRuntime.renderReplacementOwnsWorldTail();
    }
    public static boolean capturesDynamicWorldFacts() {
        return RenderObservationRuntime.capturesDynamicWorldFacts();
    }
    public static boolean dynamicEntityTerrainReady(int chunkX, int chunkZ, boolean vanillaReady) {
        return RenderObservationRuntime.dynamicEntityTerrainReady(chunkX, chunkZ, vanillaReady);
    }
    public static void sectionDirty(ClientLevel level, int x, int y, int z) {
        RenderObservationRuntime.sectionDirty(level, x, y, z);
    }
    public static void sectionDirtyWithNeighbors(ClientLevel level, int x, int y, int z) {
        RenderObservationRuntime.sectionDirtyWithNeighbors(level, x, y, z);
    }
    public static void sectionRangeDirty(
            ClientLevel level,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ
    ) {
        RenderObservationRuntime.sectionRangeDirty(level, minX, minY, minZ, maxX, maxY, maxZ);
    }
    public static void blockStateChanged(ClientLevel level, BlockPos pos, boolean changed) {
        RenderObservationRuntime.blockStateChanged(level, pos, changed);
    }
    public static void blockStateChanged(LevelChunk chunk, BlockPos pos, boolean changed) {
        RenderObservationRuntime.blockStateChanged(chunk, pos, changed);
    }
    public static void chunkPacketReplaced(LevelChunk chunk) {
        RenderObservationRuntime.chunkPacketReplaced(chunk);
    }
    public static void chunkDropped(ChunkPos pos) { RenderObservationRuntime.chunkDropped(pos); }
    public static void clientChunkCacheCenterUpdated(int x, int z) {
        RenderObservationRuntime.clientChunkCacheCenterUpdated(x, z);
    }
    public static void clientChunkCacheRadiusUpdated(int radius) {
        RenderObservationRuntime.clientChunkCacheRadiusUpdated(radius);
    }

    public enum ImmutableSourceAdmission {
        NOT_REQUIRED,
        ACCEPTED,
        RETRY_REQUIRED;

        public boolean retryRequired() { return this == RETRY_REQUIRED; }
    }

    public enum WorldPassDecision {
        VANILLA(false, true, true, true, true),
        RT_OWNED(true, false, true, false, false);

        private final boolean rtOwned;
        private final boolean prepareFeatures;
        private final boolean compileSections;
        private final boolean uploadTerrain;
        private final boolean updateOcclusion;

        WorldPassDecision(
                boolean rtOwned,
                boolean prepareFeatures,
                boolean compileSections,
                boolean uploadTerrain,
                boolean updateOcclusion
        ) {
            this.rtOwned = rtOwned;
            this.prepareFeatures = prepareFeatures;
            this.compileSections = compileSections;
            this.uploadTerrain = uploadTerrain;
            this.updateOcclusion = updateOcclusion;
        }

        public boolean rtOwned() { return rtOwned; }
        public boolean prepareFeatures() { return prepareFeatures; }
        public boolean compileSections() { return compileSections; }
        public boolean uploadTerrain() { return uploadTerrain; }
        public boolean updateOcclusion() { return updateOcclusion; }
    }
}
