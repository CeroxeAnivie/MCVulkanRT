package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.platform.FramerateLimitTracker;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector4fc;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeCameraRaycastProbe;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeBlockMutationProbe;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeRtRayCoverageProbe;
import top.ceroxe.mcvulkanrt.renderer.CameraRayMath;
import top.ceroxe.mcvulkanrt.renderer.CameraMedium;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.MinecraftEnvironmentSceneAdapter;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;
import top.ceroxe.mcvulkanrt.renderer.MinecraftRenderDistancePolicy;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.MinecraftSkySceneAdapter;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameEnvironment;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.api.TextureSamplingState;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameObservationPort;
import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort;
import top.ceroxe.mcvulkanrt.renderer.RendererQueryPort.ForegroundReuseCoverage;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundAdmissionFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtFirstFrontCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtSceneCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.RtSectionGeometryParityRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.RendererWorldInvalidation;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.AbstractSet;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mixin 到 renderer core 的窄桥。
 *
 * <p>所有异常都在这里吞掉并限流记录。观测层绝不能因为我们的诊断逻辑让 Minecraft
 * 原渲染路径崩溃；真正要失败的只应该是未来显式启用的 Vulkan RT backend。</p>
 */
class RenderObservationRuntime {
    private static final long ERROR_LOG_INTERVAL = 64L;
    private static final int DEFAULT_MAX_CHUNK_SNAPSHOTS_PER_FRAME = 1;
    private static final int DEFAULT_LOADING_MAX_CHUNK_SNAPSHOTS_PER_FRAME = 16;
    private static final int DEFAULT_MAX_DIRTY_SECTION_REFRESHES_PER_FRAME = 8;
    private static final long DEFAULT_MAX_CHUNK_FLUSH_MICROS_PER_FRAME = 250L;
    private static final long DEFAULT_LOADING_MAX_CHUNK_FLUSH_MICROS_PER_FRAME = 4_000L;
    private static final long DEFAULT_MAX_DIRTY_SECTION_FLUSH_MICROS_PER_FRAME = 250L;
    private static final int MAX_SECTION_REFRESH_ENQUEUES_PER_EVENT = 4096;
    private static final int CHUNK_PRIORITY_FAIR_DRAIN_INTERVAL = 8;
    private static final int CHUNK_PRIORITY_FAIR_QUOTA_DIVISOR = 8;
    private static final int DEFAULT_CAMERA_PROBE_INTERVAL = 120;
    private static final String MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxChunkSnapshotsPerFrame";
    private static final String MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxDirtySectionRefreshesPerFrame";
    private static final String MAX_CHUNK_FLUSH_MICROS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxChunkFlushMicrosPerFrame";
    private static final String MAX_DIRTY_SECTION_FLUSH_MICROS_PER_FRAME_PROPERTY =
            "mcvulkanrt.bridge.maxDirtySectionFlushMicrosPerFrame";
    private static final String CAMERA_PROBE_ENABLED_PROPERTY =
            "mcvulkanrt.bridge.cameraProbe.enabled";
    private static final String CAMERA_PROBE_INTERVAL_PROPERTY =
            "mcvulkanrt.bridge.cameraProbe.interval";
    private static final RenderObservationFailures HOOK_FAILURES = new RenderObservationFailures();
    private static final RenderObservationDispatch DISPATCH = new RenderObservationDispatch(HOOK_FAILURES);
    private static final RenderDynamicObservationOwner DYNAMIC = new RenderDynamicObservationOwner(DISPATCH);
    private static final RenderFrameEnvironmentOwner FRAME_ENVIRONMENT =
            new RenderFrameEnvironmentOwner(DISPATCH, DYNAMIC);
    private static final TerrainIngressOwnership TERRAIN_OWNERSHIP = new TerrainIngressOwnership();
    private static final VanillaWorldFrameGraphTiming VANILLA_WORLD_FRAME_GRAPH_TIMING =
            new VanillaWorldFrameGraphTiming();
    /* Server packets, not the local Options slider, own this cache window. */
    private static final MinecraftResidentWindowState RESIDENT_WINDOW = new MinecraftResidentWindowState();
    private static final MinecraftVisibilityState VISIBILITY_STATE = new MinecraftVisibilityState();
    /* Immutable renderer-generation and bootstrap-frustum extraction identity. */
    private static final MinecraftExtractionTargetOwner EXTRACTION_TARGETS =
            new MinecraftExtractionTargetOwner();
    private static final MinecraftVisibilityPublicationOwner VISIBILITY_PUBLICATIONS =
            new MinecraftVisibilityPublicationOwner(VISIBILITY_STATE, EXTRACTION_TARGETS);
    /*
     * Packet/drop notifications are the cheap steady-state source of truth.
     * The cache probe closes the gap when a packet was observed before a mixin
     * became active (or an injected packet callback is unavailable). It probes
     * only newly-entered camera columns after the initial window, so player
     * motion never turns into a full 65x65 cache walk every render frame.
     */
    /*
     * Packet ingress is an append-heavy dirty stream. Keep its producer side
     * O(1), like UE5's persistent primitive dirty list, and materialize an
     * immutable view only at a diagnostics/publication boundary. Copy-on-write
     * sets here used to rebuild thousands of ChunkKeys for every packet.
     */
    /* Sole owner of ticket, refresh generation, inbox and async source-worker state. */
    private static final MinecraftSourceAdmissionOwner<LevelChunk> SOURCE_ADMISSION =
            new MinecraftSourceAdmissionOwner<>(new ChunkSectionExtractor());
    /* The only bridge owner allowed to mutate or publish terrain lifetime. */
    private static final MinecraftTerrainResidencyOwner TERRAIN_RESIDENCY =
            new MinecraftTerrainResidencyOwner(
                    SOURCE_ADMISSION::retireChunks,
                    SOURCE_ADMISSION::reset
            );
    private static final MinecraftBlockMutationOwner BLOCK_MUTATIONS =
            new MinecraftBlockMutationOwner(RenderObservationRuntime::enqueueBlockMutationRefresh);
    private static final MinecraftWorldLifecycleOwner WORLD_LIFECYCLE =
            new MinecraftWorldLifecycleOwner();
    private static final MinecraftChunkIngressOwner<LevelChunk> CHUNK_INGRESS =
            new MinecraftChunkIngressOwner<>();
    private static final MinecraftChunkFlushOwner<LevelChunk> CHUNK_FLUSH =
            new MinecraftChunkFlushOwner<>(CHUNK_INGRESS);
    private static final TerrainBridgeDiagnostics TERRAIN_DIAGNOSTICS = new TerrainBridgeDiagnostics(
            SOURCE_ADMISSION.asyncPipeline()::exchangeTelemetry,
            RenderObservationRuntime::terrainAdmissionTotals
    );
    private static final MinecraftChunkAdmissionOwner<LevelChunk> CHUNK_ADMISSION =
            new MinecraftChunkAdmissionOwner<>(
                    CHUNK_INGRESS,
                    TERRAIN_DIAGNOSTICS,
                    TERRAIN_OWNERSHIP,
                    key -> extractionTarget().sectionsByChunk().getOrDefault(key, Set.of()),
                    RenderObservationRuntime::foregroundReuseCoverage,
                    RenderObservationRuntime::recordForegroundPacketAdmission
            );
    private static final MinecraftResourceReloadOwner<LevelChunk> RESOURCE_RELOADS =
            new MinecraftResourceReloadOwner<>(SOURCE_ADMISSION, CHUNK_ADMISSION);
    private static final MinecraftResidentWindowOwner<LevelChunk> RESIDENT_WINDOWS =
            new MinecraftResidentWindowOwner<>(
                    RESIDENT_WINDOW,
                    TERRAIN_RESIDENCY,
                    CHUNK_ADMISSION,
                    RenderObservationRuntime::rayGeometrySectionKeys,
                    RenderObservationRuntime::recordResidentWindowLookupFailure
            );
    private static final MinecraftSourcePublicationOwner SOURCE_PUBLICATIONS =
            new MinecraftSourcePublicationOwner(
                    SOURCE_ADMISSION,
                    TERRAIN_RESIDENCY,
                    CHUNK_INGRESS,
                    TERRAIN_DIAGNOSTICS,
                    HOOK_FAILURES,
                    TerrainIngressSource.DEFERRED_PACKET
            );
    private static final MinecraftChunkSourceAdmissionOwner<LevelChunk> CHUNK_SOURCE_ADMISSION =
            new MinecraftChunkSourceAdmissionOwner<>(
                    SOURCE_ADMISSION,
                    CHUNK_INGRESS,
                    TERRAIN_DIAGNOSTICS,
                    RenderObservationRuntime::foregroundReuseCoverage
            );
    private static final MinecraftSourceRequestOwner<LevelChunk> SOURCE_REQUESTS =
            new MinecraftSourceRequestOwner<>(
                    SOURCE_ADMISSION,
                    RenderObservationRuntime::missingReusableForegroundSections,
                    MCVulkanRT.LOGGER
            );
    private static final MinecraftSectionRefreshOwner<LevelChunk> SECTION_REFRESHES =
            new MinecraftSectionRefreshOwner<>(
                    SOURCE_ADMISSION,
                    RenderObservationRuntime::lookupLoadedChunkForSection,
                    RenderObservationRuntime::isValidLoadedChunkSection,
                    key -> VISIBILITY_STATE.target().keys().contains(key),
                    RenderObservationRuntime::refreshResidentRayGeometrySection,
                    MCVulkanRT.LOGGER,
                    HOOK_FAILURES
            );
    private static final CompiledSectionMeshDiagnostics COMPILED_MESH_DIAGNOSTICS =
            new CompiledSectionMeshDiagnostics(
                    TERRAIN_DIAGNOSTICS::workerSnapshot,
                    SOURCE_ADMISSION::pendingCompilerSnapshots
            );
    private static final RenderTakeoverBridgeOwner TAKEOVER = new RenderTakeoverBridgeOwner(
            HOOK_FAILURES,
            RenderObservationRuntime::takeoverOwnershipSnapshot
    );
    private static final MinecraftChunkFlushTransactionOwner<LevelChunk> CHUNK_FLUSH_TRANSACTIONS =
            new MinecraftChunkFlushTransactionOwner<>(
                    CHUNK_INGRESS,
                    CHUNK_FLUSH,
                    CHUNK_SOURCE_ADMISSION,
                    TERRAIN_DIAGNOSTICS,
                    new MinecraftChunkFlushTransactionOwner.FlushTelemetry() {
                        @Override
                        public void foreground(long elapsedNanos, int before, int after) {
                            TAKEOVER.recordForegroundChunkFlush(elapsedNanos, before, after);
                        }

                        @Override
                        public void resident(long elapsedNanos, int before, int after) {
                            TAKEOVER.recordResidentChunkFlush(elapsedNanos, before, after);
                        }
                    }
            );
    private static final RenderFrameStateOwner FRAME_STATE =
            new RenderFrameStateOwner(DISPATCH, RenderObservationRuntime::onFrameStateAccepted);
    private static final MinecraftFrameEndOwner FRAME_END = new MinecraftFrameEndOwner(
            RenderObservationRuntime::renderReplacementBootstrapPending,
            RenderObservationRuntime::flushCompiledForegroundSectionSnapshots,
            RenderObservationRuntime::flushPendingChunkReplacements,
            RenderObservationRuntime::flushPendingResidentChunkReplacements,
            RenderObservationRuntime::flushPendingSectionRefreshes,
            TAKEOVER::publishCurrent,
            () -> invokeFrame("frameEnd", RendererFrameObservationPort::onObservedFrameEnd),
            RenderObservationRuntime::acceptedFrameSequence,
            SmokeBlockMutationProbe::afterFrame
    );

    private RenderObservationRuntime() {
    }

    public static void frameStart(boolean tick) {
        TAKEOVER.beginFrame(MinecraftRenderFrameTiming.currentFrameSequence());
        MinecraftRenderDistancePolicy.applyDefault(Minecraft.getInstance());
        VanillaSubmitCaptureContext.frameStart();
        boolean loadingScreenActive = levelLoadingScreenActive();
        prewarmLoadingTerrain(loadingScreenActive);
        invokeFrame("frameStart", renderer -> {
            renderer.onObservedLoadingScreenState(loadingScreenActive);
            renderer.onObservedFrameStart(tick);
        });
    }

    /** Called after vanilla LevelLoadingScreen has actually released its screen. */
    public static void levelLoadingScreenHidden() {
        RtFirstFrontCausalityRecorder.recordLifecycle("mcLoadingHidden", visibleSectionClassification());
        invokeFrame("levelLoadingScreenHidden", RendererFrameObservationPort::onObservedLoadingScreenHidden);
    }

    /**
     * Records vanilla's level-ready edge. RT work is intentionally not advanced
     * here: this callback shares Minecraft's render thread and used to duplicate
     * the upload-boundary pump in the same frame.
     */
    public static void levelLoadingScreenReady() {
        takeoverLifecycleEdge("loadingReadyObserved");
    }

    public static void takeoverLifecycleEdge(String edge) {
        RtTakeoverTimeline.logEdge(edge, visibleSectionClassification());
    }

    public static void worldChanged(ClientLevel level) {
        if (!WORLD_LIFECYCLE.installWorld(level)) {
            return;
        }
        resetObservedWorld("worldChanged");
    }

    /** Mirrors Minecraft's direct level-null teardown paths, which do not call setLevel. */
    public static void clientLevelCleared() {
        if (WORLD_LIFECYCLE.clearWorld()) {
            resetObservedWorld("clientLevelCleared");
        }
    }

    /** Performs the one terminal client-lifecycle transaction before renderer/device shutdown. */
    public static void shutdownClient() {
        if (!WORLD_LIFECYCLE.shutdownClient()) {
            return;
        }
        resetObservedWorld("clientShutdown");
        MCVulkanRT.closeRendererClientResources();
    }

    private static void resetObservedWorld(String lifecycleEdge) {
        FRAME_STATE.reset();
        FRAME_ENVIRONMENT.reset();
        VISIBILITY_STATE.reset();
        VISIBILITY_PUBLICATIONS.reset();
        EXTRACTION_TARGETS.reset();
        CHUNK_INGRESS.reset();
        RESOURCE_RELOADS.reset();
        RESIDENT_WINDOW.reset();
        TERRAIN_OWNERSHIP.reset();
        TERRAIN_DIAGNOSTICS.reset();
        COMPILED_MESH_DIAGNOSTICS.reset();
        VANILLA_WORLD_FRAME_GRAPH_TIMING.reset();
        TAKEOVER.reset();
        RtForegroundAdmissionFlightRecorder.reset();
        RtFirstFrontCausalityRecorder.reset();
        RtSceneCausalityRecorder.reset();
        SectionLifecycleFlightRecorder.reset();
        RtSectionGeometryParityRecorder.reset();
        VanillaSubmitCaptureContext.frameStart();
        TERRAIN_RESIDENCY.resetWorld(MCVulkanRT.sceneObservations());
    }

    public static void textureAnimationsTick() {
        try {
            VanillaMaterialExtractor.advanceAnimations();
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=textureAnimationsTick, failures={}",
                        count,
                        throwable
                );
            }
        }
    }

    /** Records an asynchronous vanilla resource reload without granting it renderer ownership. */
    public static void resourceReloadObserved(CompletableFuture<Void> reload) {
        WORLD_LIFECYCLE.observeResourceReload(reload);
    }

    /** Applies completed resource facts at the same render-thread boundary as all other bridge input. */
    public static void applyCompletedResourceReloads() {
        MinecraftWorldLifecycleOwner.ResourceReloadCommit commit =
                WORLD_LIFECYCLE.applyCompletedResourceReloads();
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft == null ? null : minecraft.level;
        RESOURCE_RELOADS.apply(
                commit,
                TERRAIN_RESIDENCY.snapshot().residentChunks(),
                key -> level == null
                        ? null
                        : level.getChunkSource().getChunk(key.x(), key.z(), ChunkStatus.FULL, false)
        );
    }

    public static void frameThrottleState(Minecraft minecraft) {
        invoke("frameThrottleState", observation -> observation.onObservedFrameThrottleState(frameThrottleSummary(minecraft)));
    }

    public static void frameEnd() {
        FRAME_END.execute();
    }

    private static long acceptedFrameSequence() {
        RendererFrameState frameState = FRAME_STATE.latest();
        return frameState != null && frameState.valid() ? frameState.sequence() : -1L;
    }

    /** Marks the original LevelRenderer frame-graph execution boundary. */
    public static void vanillaWorldFrameGraphBegin() {
        VANILLA_WORLD_FRAME_GRAPH_TIMING.begin();
    }

    /**
     * Records actual vanilla world-raster cost once per smoke second. This
     * method is observation-only; it always runs the original frame graph.
     */
    public static void vanillaWorldFrameGraphEnd() {
        VANILLA_WORLD_FRAME_GRAPH_TIMING.end();
    }

    private static void flushCompiledForegroundSectionSnapshots(boolean bootstrapPending) {
        ExtractionTarget extractionTarget = extractionTarget();
        RendererUpdateLoop.BacklogSnapshot backlog = rendererBacklogSnapshot();
        Minecraft minecraft = Minecraft.getInstance();
        SOURCE_PUBLICATIONS.flush(
                extractionTarget.membership(),
                compiledSnapshotDrainBudget(backlog, bootstrapPending),
                minecraft == null ? null : minecraft.level,
                MCVulkanRT.sceneObservations()
        );
    }

    public static void prepareRtTerrainFrame(int renderDistanceSections) {
        long start = System.nanoTime();
        boolean loadingScreenActive = levelLoadingScreenActive();
        /*
         * LevelLoadingScreen belongs to Minecraft's player-section lifecycle. It can
         * remain visible after the first complete RT front is committed, so using it
         * as an ingestion permit turns background resident convergence into an
         * unbounded render-thread transaction during RT ACTIVE. Bootstrap capacity
         * exists solely to create that first complete front; steady-state frameEnd()
         * owns all later bounded streaming.
         */
        boolean bootstrapIngestionActive = bootstrapIngestionActive(!renderReplacementBootstrapPending());
        if (bootstrapIngestionActive) {
            flushPendingChunkReplacements(true);
            flushPendingSectionRefreshes();
        }
        int checkedRenderDistance = Math.max(1, renderDistanceSections);
        invokeFrame(
                "rtTerrainFramePreparation",
                renderer -> renderer.onObservedTerrainFramePreparation(
                        checkedRenderDistance,
                        loadingScreenActive,
                        pendingBridgeChunkKeys(
                                CHUNK_INGRESS.foreground().snapshotKeys(),
                                CHUNK_INGRESS.resident().snapshotKeys()
                        ),
                        SOURCE_ADMISSION.pendingRefreshes().snapshotKeys()
                )
        );
        TAKEOVER.recordTerrainPrepare(System.nanoTime() - start);
    }

    /**
     * Advances already-submitted bootstrap work at natural boundaries inside
     * LevelRenderer.render(). This never waits for workers or the GPU; each call
     * only merges completed CPU results and polls existing Vulkan submissions.
     */
    public static void pumpRtBootstrap() {
        if (!renderReplacementBootstrapPending()) {
            return;
        }
        long start = System.nanoTime();
        try {
        invokeFrame("rtBootstrapPump", RendererFrameObservationPort::onObservedRtBootstrapPump);
        } finally {
            TAKEOVER.recordBootstrapPump(System.nanoTime() - start);
        }
    }

    static Set<ChunkKey> pendingBridgeChunkKeys(
            Set<ChunkKey> foregroundChunkKeys,
            Set<ChunkKey> residentChunkKeys
    ) {
        if (foregroundChunkKeys.isEmpty()) {
            return Set.copyOf(residentChunkKeys);
        }
        if (residentChunkKeys.isEmpty()) {
            return Set.copyOf(foregroundChunkKeys);
        }
        LinkedHashSet<ChunkKey> pendingChunkKeys = new LinkedHashSet<>(foregroundChunkKeys);
        pendingChunkKeys.addAll(residentChunkKeys);
        return Set.copyOf(pendingChunkKeys);
    }

    public static void gameLevelRenderStart() {
        invoke("gameLevelRenderStart", RendererFrameObservationPort::onObservedGameLevelRenderStart);
    }

    public static void gameLevelRenderEnd() {
        invoke("gameLevelRenderEnd", RendererFrameObservationPort::onObservedGameLevelRenderEnd);
    }

    public static void levelRendererStart(boolean renderBlockOutline, boolean renderBlockEntities) {
        TAKEOVER.beginLevelRenderer();
        invoke("levelRendererStart", observation -> observation.onObservedLevelRendererStart(
                renderBlockOutline, renderBlockEntities
        ));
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
        FRAME_STATE.observe(
                cameraRenderState,
                levelModelViewMatrix,
                targetWidth,
                targetHeight,
                frameEnvironment,
                renderBlockOutline,
                renderBlockEntities,
                textureSampling
        );
    }

    private static void onFrameStateAccepted(
            RendererFrameState frameState,
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix,
            TextureSamplingState textureSampling
    ) {
        refreshResidentChunkWindow(frameState);
        logCameraProbe(frameState, cameraRenderState, levelModelViewMatrix);
    }

    public static String visibleSections(Iterable<SectionRenderDispatcher.RenderSection> visibleSections) {
        return VISIBILITY_PUBLICATIONS.publish(
                visibleSections,
                TERRAIN_RESIDENCY.snapshot(),
                renderReplacementBootstrapPending(),
                next -> invokeFrame(
                        "visibleSections",
                        renderer -> renderer.onObservedVisibleSections(next, next)
                ),
                RenderObservationRuntime::refreshRtSourcePreparationExtractionTarget
        );
    }
    /** Pure ray-geometry ownership contract shared by live coverage and tests. */
    static boolean sectionOwnsRayGeometry(boolean hasOnlyAir, boolean hasFluid) {
        return !hasOnlyAir || hasFluid;
    }

    private static Set<SectionKey> rayGeometrySectionKeys(ChunkKey chunkKey, LevelChunk chunk) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        Objects.requireNonNull(chunk, "chunk");
        LinkedHashSet<SectionKey> geometry = new LinkedHashSet<>();
        LevelChunkSection[] sections = chunk.getSections();
        int minSectionY = chunk.getMinSectionY();
        for (int index = 0; index < sections.length; index++) {
            LevelChunkSection section = sections[index];
            if (section != null && sectionOwnsRayGeometry(section.hasOnlyAir(), section.hasFluid())) {
                geometry.add(new SectionKey(chunkKey.x(), minSectionY + index, chunkKey.z()));
            }
        }
        return Set.copyOf(geometry);
    }

    private static MinecraftTerrainResidencyOwner.LoadedObservation observeLoadedChunkTruth(
            ChunkKey chunkKey,
            LevelChunk chunk
    ) {
        return TERRAIN_RESIDENCY.observeLoadedChunk(
                chunkKey,
                rayGeometrySectionKeys(chunkKey, chunk)
        );
    }

    private static void refreshResidentRayGeometrySection(LevelChunk chunk, SectionKey key) {
        if (chunk == null || key == null) {
            return;
        }
        int sectionIndex = chunk.getSectionIndexFromSectionY(key.y());
        LevelChunkSection[] sections = chunk.getSections();
        boolean ownsGeometry = sectionIndex >= 0
                && sectionIndex < sections.length
                && sections[sectionIndex] != null
                && sectionOwnsRayGeometry(
                        sections[sectionIndex].hasOnlyAir(),
                        sections[sectionIndex].hasFluid()
                );
        TERRAIN_RESIDENCY.updateSectionGeometry(key, ownsGeometry);
    }

    /** Non-generating CFR cache lookup used by the sole section-refresh owner. */
    private static LevelChunk lookupLoadedChunkForSection(SectionKey key) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft == null ? null : minecraft.level;
        return level == null || key == null
                ? null
                : level.getChunkSource().getChunk(key.x(), key.z(), ChunkStatus.FULL, false);
    }

    private static boolean isValidLoadedChunkSection(LevelChunk chunk, SectionKey key) {
        if (chunk == null || key == null) return false;
        int index = chunk.getSectionIndexFromSectionY(key.y());
        return index >= 0 && index < chunk.getSections().length;
    }

    /**
     * Keeps first-front compiler admission bounded by Minecraft's authoritative
     * frustum. Resident ray coverage is deliberately not an input here: it is
     * consumed only after those sections already have renderer-owned sources.
     */
    static Set<SectionKey> foregroundSourceTicketKeys(Set<SectionKey> rasterVisibleKeys) {
        return Set.copyOf(Objects.requireNonNull(rasterVisibleKeys, "rasterVisibleKeys"));
    }

    static Set<ChunkKey> rayCoverageChunkColumns(Set<ChunkKey> rasterColumns, Set<ChunkKey> residentColumns) {
        Objects.requireNonNull(rasterColumns, "rasterColumns");
        Objects.requireNonNull(residentColumns, "residentColumns");
        if (residentColumns.isEmpty()) {
            return Set.copyOf(rasterColumns);
        }
        LinkedHashSet<ChunkKey> coverage = new LinkedHashSet<>(rasterColumns);
        coverage.addAll(residentColumns);
        return Set.copyOf(coverage);
    }

    /**
     * Captures authoritative region facts and, when present, samples transient
     * vanilla MeshData before the CompileTask closes it.
     */
    public static void compiledSectionMeshProduced(
            SectionPos sectionPos,
            RenderSectionRegion region,
            SectionCompiler.Results results
    ) {
        if (sectionPos == null || region == null || results == null) {
            return;
        }
        SectionKey key = new SectionKey(sectionPos.x(), sectionPos.y(), sectionPos.z());
        SectionRenderTrace liveTrace = SectionRenderTraceRecorder.enabled()
                ? LiveVanillaSectionTraceCapture.consume(key, results)
                : null;
        compiledSectionMeshProduced(sectionPos, region, results, liveTrace);
    }

    /** Same observation path when the production bridge already consumed the live trace. */
    public static void compiledSectionMeshProduced(
            SectionPos sectionPos,
            RenderSectionRegion region,
            SectionCompiler.Results results,
            SectionRenderTrace liveTrace
    ) {
        if (sectionPos == null || region == null || results == null) {
            return;
        }
        SectionKey key = new SectionKey(sectionPos.x(), sectionPos.y(), sectionPos.z());
        /*
         * Minecraft compiles sections outside the RT build generation as part of
         * its own streaming and invalidation work.  Its immutable region is
         * authoritative, but copying all 4096 voxels before discovering that RT
         * cannot consume the result burns worker CPU and starves the foreground.
         * The immutable target snapshot is the ticket: check it before copying,
         * then validate the same key against the latest ticket after copying.
         */
        Set<SectionKey> extractionTicket = SOURCE_ADMISSION.admissionTicket();
        try {
            java.util.function.Consumer<SectionVoxelSnapshot> traceAttachment =
                    SectionRenderTraceRecorder.enabled()
                            ? snapshot -> SectionRenderTraceRecorder.attachVanilla(
                                    snapshot,
                                    liveTrace != null
                                            ? liveTrace
                                            : VanillaCompiledSectionTraceCapture.capture(key, results.renderedLayers)
                            )
                            : null;
            MinecraftSourceAdmissionOwner.CompilerCaptureResult capture =
                    SOURCE_ADMISSION.captureCompiledRegion(key, region, sectionPos, traceAttachment);
            if (capture.captured()) {
                SectionVoxelSnapshot snapshot = capture.snapshot();
                SectionLifecycleFlightRecorder.record(
                        SectionLifecycleFlightRecorder.STAGE_SOURCE_CAPTURED,
                        SectionLifecycleFlightRecorder.SOURCE_HOST_COMPILE,
                        SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                        snapshot, -1L, -1L, -1L, 0,
                        SOURCE_ADMISSION.pendingCompilerSnapshots(), snapshot.primitivePayloadBytes()
                );
                if (capture.published()) {
                    TERRAIN_DIAGNOSTICS.recordActiveFallbackCompiledSourceArrival(key);
                }
                SectionLifecycleFlightRecorder.record(
                        capture.published()
                                ? SectionLifecycleFlightRecorder.STAGE_SOURCE_PUBLISHED
                                : SectionLifecycleFlightRecorder.STAGE_SOURCE_REJECTED,
                        SectionLifecycleFlightRecorder.SOURCE_HOST_COMPILE,
                        capture.published()
                                ? SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED
                                : SectionLifecycleFlightRecorder.OUTCOME_STALE,
                        snapshot, -1L, -1L, -1L, 0,
                        SOURCE_ADMISSION.pendingCompilerSnapshots(), capture.ticketChanged() ? 1L : 0L
                );
                if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                    RtSectionGeometryParityRecorder.recordWorkerSnapshot(snapshot);
                    TERRAIN_DIAGNOSTICS.recordCompiledSnapshot(
                            capture.ticketChanged(),
                            capture.published(),
                            capture.elapsedNanos(),
                            snapshot.primitivePayloadBytes()
                    );
                }
            } else if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                TERRAIN_DIAGNOSTICS.recordCompiledPreflightRejected();
                classifyCompiledSnapshotPreflightRejection(key, extractionTicket);
            }
        } catch (RuntimeException | LinkageError throwable) {
            long failures = TERRAIN_DIAGNOSTICS.recordCompiledSnapshotFailure();
            if (failures <= 4L || failures % ERROR_LOG_INTERVAL == 0L) {
                MCVulkanRT.LOGGER.warn(
                        "compiled RT section snapshot failed: section=({}, {}, {}), failures={}, fallback=renderThreadLevelChunk",
                        sectionPos.x(), sectionPos.y(), sectionPos.z(), failures, throwable
                );
            }
        }
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        COMPILED_MESH_DIAGNOSTICS.record(sectionPos, results);
    }

    /**
     * Admits the immutable source already built by Minecraft's LevelExtractor.
     * It deliberately runs before the vanilla compiler is allowed to consume
     * the region, so RT can keep progressing after RT ownership suppresses the
     * OpenGL compiler path. No ClientLevel or SectionCopy traversal occurs here.
     */
    public static ImmutableSourceAdmission levelExtractorSectionUpdateSource(
            long sectionNode,
            BlockAndTintGetter region
    ) {
        return levelExtractorSectionUpdateSource(sectionNode, region, false);
    }

    public static ImmutableSourceAdmission levelExtractorSectionUpdateSource(
            long sectionNode,
            BlockAndTintGetter region,
            boolean playerChanged
    ) {
        SectionKey key = new SectionKey(SectionPos.x(sectionNode), SectionPos.y(sectionNode), SectionPos.z(sectionNode));
        MinecraftSourceAdmissionOwner.SourceAdmissionResult result =
                SOURCE_ADMISSION.admitExistingRegion(key, region, playerChanged);
        AsyncRtSectionSnapshotPipeline.SourceAdmission submission = result.submission();
        if (submission != null) {
            SectionLifecycleFlightRecorder.record(
                    submission.accepted()
                            ? SectionLifecycleFlightRecorder.STAGE_SOURCE_ADMITTED
                            : SectionLifecycleFlightRecorder.STAGE_SOURCE_REJECTED,
                    SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                    submission.outcome().jfrOutcome(),
                    result.key(),
                    result.sourceFlags(),
                    submission.version(),
                    result.mutationGeneration() > 0L ? result.mutationGeneration() : -1L,
                    -1L,
                    0,
                    submission.queueDepth(),
                    submission.outcome().ordinal()
            );
        }
        return switch (result.decision()) {
            case NOT_REQUIRED -> ImmutableSourceAdmission.NOT_REQUIRED;
            case ACCEPTED -> ImmutableSourceAdmission.ACCEPTED;
            case RETRY_REQUIRED -> ImmutableSourceAdmission.RETRY_REQUIRED;
        };
    }

    static boolean immutableSourceTicketPermitsAdmission(
            boolean mutationTicketPresent,
            boolean bootstrapTicketPresent
    ) {
        return MinecraftSourceAdmissionOwner.immutableSourceTicketPermitsAdmission(
                mutationTicketPresent,
                bootstrapTicketPresent
        );
    }

    static boolean shouldReuseCurrentImmutableSource(
            boolean mutationTicketPresent,
            boolean currentSourcePresent
    ) {
        return MinecraftSourceAdmissionOwner.shouldReuseCurrentImmutableSource(
                mutationTicketPresent,
                currentSourcePresent
        );
    }

    static boolean immutableSourceRequiredForCurrentTarget(
            boolean mutationTicketPresent,
            boolean targetContainsSection
    ) {
        return MinecraftSourceAdmissionOwner.immutableSourceRequiredForCurrentTarget(
                mutationTicketPresent,
                targetContainsSection
        );
    }

    public enum ImmutableSourceAdmission {
        NOT_REQUIRED,
        ACCEPTED,
        RETRY_REQUIRED;

        public boolean retryRequired() {
            return this == RETRY_REQUIRED;
        }
    }

    /**
     * Marks source-missing view sections and producer-owned mutations dirty
     * before LevelExtractor gathers immutable regions. View membership ranks
     * work; it never discards a mutation generation. The RT path still hands
     * source production to Minecraft's SectionUpdateTracker and bounds the
     * admission burst.
     */
    public static void requestVisibleSectionsForImmutableSource(SectionUpdateTracker tracker) {
        if (tracker == null) {
            return;
        }
        RendererFrameState frameState = FRAME_STATE.latest();
        ExtractionTarget extractionTarget = extractionTarget();
        RendererUpdateLoop.BacklogSnapshot backlog = rendererBacklogSnapshot();
        MinecraftSourceRequestOwner.RequestResult result = SOURCE_REQUESTS.request(
                extractionTarget.membership(),
                frameState,
                backlog,
                key -> tracker.setDirty(key.x(), key.y(), key.z(), false)
        );
        if (result.duplicateFrame()) return;
        MinecraftSourceAdmissionOwner.SourceAdmissionPlan plan = result.plan();
        long frameSequence = result.frameSequence();
        int requested = plan.ticket().size();
        if (requested != 0) {
            RtTakeoverTimeline.logEdgeOnce(
                    "rtImmutableSourceRequest:" + frameSequence + ':' + requested,
                    "rtImmutableSourceRequest",
                    "frame=" + frameSequence + ", requested=" + requested
                            + ", admissionTarget=" + plan.retentionTarget().size()
            );
        }
    }

    static int interactiveSourceAdmissionSlots(
            int availableSlots,
            RendererUpdateLoop.BacklogSnapshot backlog
    ) {
        Objects.requireNonNull(backlog, "backlog");
        return MinecraftSourceAdmissionOwner.interactiveSlots(availableSlots);
    }

    static int foregroundSourceAdmissionSlots(
            int availableSlots,
            RendererUpdateLoop.BacklogSnapshot backlog
    ) {
        Objects.requireNonNull(backlog, "backlog");
        return MinecraftSourceAdmissionOwner.foregroundSlots(availableSlots, backlog.isCpuBackpressured());
    }

    /** Returns the bounded source-production ticket selected for this extraction frame. */
    public static Set<SectionKey> immutableSourceTargetSectionKeys() {
        return SOURCE_ADMISSION.admissionTicket();
    }

    /**
     * Retains only this frame's bounded admission budget while scanning the
     * coherent missing-source view. Sorting the whole 32-chunk target merely to
     * dirty sixteen sections turned source admission itself into a main-thread
     * loading stall.
     */
    /**
     * Keeps lifecycle recovery independent from ordinary streaming backpressure. A large renderer
     * backlog reserves at most one foreground admission for ordinary refresh and lends every other
     * available slot to exact-source recovery; genuine CPU saturation still clamps the shared
     * executor before this policy is evaluated.
     */
    public static void frustumVisibleSectionsPublished(
            Iterable<SectionRenderDispatcher.RenderSection> visibleSections
    ) {
        String classification = visibleSections(visibleSections);
        RtTakeoverTimeline.logEdge("frustumPublished", classification);
    }

    private static String visibleSectionClassification() {
        return VISIBILITY_PUBLICATIONS.classification();
    }

    /**
     * Closes one LevelRenderer invocation while preserving who owned its world
     * frame graph.  A successful RT replacement cancels the raster graph but
     * still executes Minecraft's compile/upload/occlusion tail, so this flag
     * must travel separately from the common end-of-method callback.
     */
    public static void levelRendererEnd(
            RenderTarget mainRenderTarget,
            boolean vanillaWorldFrameGraphExecuted
    ) {
        invoke("levelRendererEnd", RendererFrameObservationPort::onObservedLevelRendererTelemetryEnd);
        invokeFrame(
                "levelRendererPresentation",
                renderer -> renderer.onObservedLevelRendererEnd(mainRenderTarget, vanillaWorldFrameGraphExecuted)
        );
    }

    public static void levelRendererTelemetryEnd() {
        invoke("levelRendererTelemetryEnd", RendererFrameObservationPort::onObservedLevelRendererTelemetryEnd);
    }

    public static void lightmapRenderState(LightmapRenderState state) {
        FRAME_ENVIRONMENT.lightmap(state);
    }

    public static void skyRenderState(SkyRenderState state) {
        FRAME_ENVIRONMENT.sky(state);
    }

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
        return FRAME_ENVIRONMENT.environment(
                cameraState,
                weatherState,
                cloudColor,
                cloudHeight,
                gameTime,
                cloudStatus,
                cloudRange,
                partialTicks,
                fallbackFogColor,
                skyVisible
        );
    }

    public static void dynamicScene(DynamicRenderScene dynamicScene) {
        DYNAMIC.scene(dynamicScene);
    }

    public static void dynamicFrameCollectionStart() {
        DYNAMIC.collectionStart();
    }

    public static void dynamicFrameCollectionEnd() {
        DYNAMIC.collectionEnd();
    }

    public static void dynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive) {
        DYNAMIC.primitive(primitive);
    }

    public static void dynamicModelInstance(DynamicRenderScene.DynamicModelInstance instance) {
        dynamicModelObservation(instance);
    }

    public static void dynamicModelObservation(DynamicRenderScene.DynamicModelObservation observation) {
        DYNAMIC.model(observation);
    }

    public static void dynamicParticle(DynamicRenderScene.BillboardParticle particle) {
        DYNAMIC.particle(particle);
    }

    public static void dynamicBeam(DynamicRenderScene.Beam beam) {
        DYNAMIC.beam(beam);
    }

    public static void dynamicBlockDecal(DynamicRenderScene.BlockDecal decal) {
        DYNAMIC.blockDecal(decal);
    }

    public static void dynamicWeatherColumn(DynamicRenderScene.WeatherColumn column) {
        DYNAMIC.weather(column);
    }

    public static void dynamicCelestialBody(DynamicRenderScene.CelestialBody body) {
        DYNAMIC.celestial(body);
    }

    public static void dynamicLight(DynamicRenderScene.SceneLight light) {
        DYNAMIC.light(light);
    }

    public static void dynamicEnvironmentState(DynamicRenderScene.EnvironmentState state) {
        DYNAMIC.environment(state);
    }

    public static void clearDynamicScene() {
        DYNAMIC.clear();
    }

    public static boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        return TAKEOVER.tryReplaceLevelRender(mainRenderTarget);
    }

    /**
     * Presents a committed RT frame before vanilla's world frame graph runs.
     * Returning true authorizes the RT-owned tail policy: preserve section
     * compilation and occlusion state advancement, while skipping feature
     * preparation, raster terrain upload and the duplicate world frame graph.
     */
    public static boolean tryReplaceLevelRenderBeforeVanillaWorldFrameGraph(RenderTarget mainRenderTarget) {
        return TAKEOVER.tryOwnWorldTail(mainRenderTarget);
    }

    public static WorldPassDecision decideWorldPassBeforeVanillaFrameGraph(RenderTarget mainRenderTarget) {
        return tryReplaceLevelRenderBeforeVanillaWorldFrameGraph(mainRenderTarget)
                ? WorldPassDecision.RT_OWNED
                : WorldPassDecision.VANILLA;
    }

    /** One authoritative execution contract for the tail of LevelRenderer.render(). */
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

        public boolean rtOwned() {
            return rtOwned;
        }

        public boolean prepareFeatures() {
            return prepareFeatures;
        }

        public boolean compileSections() {
            return compileSections;
        }

        public boolean uploadTerrain() {
            return uploadTerrain;
        }

        public boolean updateOcclusion() {
            return updateOcclusion;
        }
    }

    /** Returns and clears the per-invocation early-presentation marker. */
    public static boolean consumeRtOwnedWorldFrameGraph() {
        return TAKEOVER.consumeRtOwnedWorldFrameGraph();
    }

    /** Snapshot of the bridge work associated with the current Minecraft outer frame. */
    public static RtTakeoverBridgeTelemetry.Snapshot takeoverBridgeTelemetrySnapshot() {
        return TAKEOVER.currentTelemetry();
    }

    /** Completed bridge work for the outer Minecraft frame that just ended. */
    public static RtTakeoverBridgeTelemetry.Snapshot completedTakeoverBridgeTelemetrySnapshot() {
        return TAKEOVER.completedTelemetry();
    }

    public static boolean renderReplacementOwnsWorldTail() {
        return TAKEOVER.renderReplacementOwnsWorldTail();
    }

    public static boolean capturesDynamicWorldFacts() {
        return TAKEOVER.capturesDynamicWorldFacts();
    }

    public static boolean dynamicEntityTerrainReady(int chunkX, int chunkZ, boolean vanillaReady) {
        return TAKEOVER.dynamicEntityTerrainReady(chunkX, chunkZ, vanillaReady);
    }

    public static void sectionDirtyWithNeighbors(int sectionX, int sectionY, int sectionZ) {
        queueWorldInvalidation(RendererWorldInvalidation.sectionDirtyWithNeighbors(sectionX, sectionY, sectionZ));
    }

    public static void sectionDirty(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        if (shouldEnqueueLightSectionRefresh(hasPendingChunkSnapshot(sectionX, sectionZ))) {
            enqueueSectionRefresh(
                    level,
                    sectionX,
                    sectionY,
                    sectionZ,
                    SceneUpdateBatch.sourceFlagsForRenderDirty()
            );
            return;
        }
        TERRAIN_OWNERSHIP.recordLightRefreshCoveredByChunk();
    }

    /**
     * A pending complete chunk snapshot is extracted after Minecraft has applied
     * queued light data, so it already captures the section's final sky/block
     * light values. Once that snapshot has drained, later light notifications
     * must remain independent refreshes.
     */
    static boolean shouldEnqueueLightSectionRefresh(boolean completeChunkSnapshotPending) {
        return !completeChunkSnapshotPending;
    }

    private static boolean hasPendingChunkSnapshot(int chunkX, int chunkZ) {
        return CHUNK_INGRESS.hasPendingSnapshot(new ChunkKey(chunkX, chunkZ));
    }

    public static void sectionDirtyWithNeighbors(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        sectionDirtyWithNeighbors(sectionX, sectionY, sectionZ);
    }

    public static void sectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                                         int sectionMaxX, int sectionMaxY, int sectionMaxZ) {
        queueWorldInvalidation(RendererWorldInvalidation.sectionRangeDirty(
                sectionMinX, sectionMinY, sectionMinZ, sectionMaxX, sectionMaxY, sectionMaxZ
        ));
    }

    public static void sectionRangeDirty(
            ClientLevel level,
            int sectionMinX,
            int sectionMinY,
            int sectionMinZ,
            int sectionMaxX,
            int sectionMaxY,
            int sectionMaxZ
    ) {
        sectionRangeDirty(sectionMinX, sectionMinY, sectionMinZ, sectionMaxX, sectionMaxY, sectionMaxZ);
    }

    public static void blockStateChanged(ClientLevel level, BlockPos pos, boolean changed) {
        BLOCK_MUTATIONS.observeBlockStateChange(level, pos, changed);
    }

    public static void blockStateChanged(LevelChunk chunk, BlockPos pos, boolean changed) {
        if (chunk == null || pos == null) {
            return;
        }
        if (!(chunk.getLevel() instanceof ClientLevel clientLevel)) {
            return;
        }
        blockStateChanged(clientLevel, pos, changed);
    }

    public static void chunkPacketReplaced(ChunkPos pos) {
        if (pos == null) {
            return;
        }
        queueWorldInvalidation(RendererWorldInvalidation.chunkPacketReplacement(pos.x(), pos.z()));
    }

    public static void chunkPacketReplaced(LevelChunk chunk) {
        if (!isClientRenderSceneChunk(chunk)) {
            return;
        }

        ChunkPos pos = chunk.getPos();
        ChunkKey chunkKey = new ChunkKey(pos.x(), pos.z());
        observeLoadedChunkTruth(chunkKey, chunk);
        recordPacketGeneration(chunkKey);
        RendererFrameState frameState = FRAME_STATE.latest();
        if (frameState == null || !frameState.valid()) {
            CHUNK_INGRESS.unclassified().enqueue(
                    chunkKey, chunk, true, TerrainIngressSource.PACKET
            );
            return;
        }
        if (ChunkColumnAdmission.admitsPacket(chunkKey, extractionTargetChunkColumns(), frameState)) {
            enqueueForegroundChunkReplacement(chunkKey, chunk, true, TerrainIngressSource.PACKET);
            return;
        }
        markBackgroundChunkInvalidation(chunkKey, false);
    }

    static boolean isClientRenderSceneChunk(LevelChunk chunk) {
        return chunk != null && ownsClientRenderScene(chunk.getLevel());
    }

    static boolean ownsClientRenderScene(Object level) {
        return level instanceof ClientLevel;
    }

    public static void chunkDropped(ChunkPos pos) {
        if (pos == null) {
            return;
        }
        CompactSectionRenderRegion.forgetChunk(pos);
        ChunkKey chunkKey = new ChunkKey(pos.x(), pos.z());
        CHUNK_INGRESS.retireChunk(chunkKey);
        removeSnapshottedChunkKey(chunkKey);
        TERRAIN_RESIDENCY.retireChunkAndPublish(chunkKey, MCVulkanRT.sceneObservations());
    }

    private static void flushPendingChunkReplacements(boolean bootstrapIngestionActive) {
        ExtractionTarget extractionTarget = extractionTarget();
        int maxChunks = foregroundChunkSnapshotBudget(
                chunkSnapshotBudgetThisFrame(rendererBacklogSnapshot(), bootstrapIngestionActive),
                bootstrapIngestionActive,
                extractionTarget.keys()
        );
        long deadlineNanos = flushDeadlineNanos(
                bootstrapIngestionActive
                        ? DEFAULT_LOADING_MAX_CHUNK_FLUSH_MICROS_PER_FRAME
                        : maxChunkFlushMicrosPerFrame()
        );
        CHUNK_FLUSH_TRANSACTIONS.flushForeground(
                maxChunks,
                deadlineNanos,
                FRAME_STATE.latest(),
                extractionTarget,
                bootstrapIngestionActive
        );
    }

    private static void flushPendingResidentChunkReplacements(boolean bootstrapIngestionActive) {
        RendererUpdateLoop.BacklogSnapshot backlog = rendererBacklogSnapshot();
        int maxChunks = chunkSnapshotBudgetThisFrame(backlog, bootstrapIngestionActive);
        long deadlineNanos = flushDeadlineNanos(
                bootstrapIngestionActive
                        ? DEFAULT_LOADING_MAX_CHUNK_FLUSH_MICROS_PER_FRAME
                        : maxChunkFlushMicrosPerFrame()
        );
        CHUNK_FLUSH_TRANSACTIONS.flushResident(
                maxChunks,
                deadlineNanos,
                FRAME_STATE.latest(),
                extractionTarget(),
                bootstrapIngestionActive
        );
    }

    private static void enqueueSectionRefresh(
            ClientLevel level,
            int sectionX,
            int sectionY,
            int sectionZ,
            int sourceFlags
    ) {
        if (level == null) return;
        SECTION_REFRESHES.enqueue(new SectionKey(sectionX, sectionY, sectionZ), sourceFlags);
    }

    private static void flushPendingSectionRefreshes() {
        long start = System.nanoTime();
        int before = SOURCE_ADMISSION.pendingRefreshes().pendingSections();
        if (before == 0) {
            TAKEOVER.recordSectionRefreshFlush(0L, before, before);
            return;
        }
        int maxSections = dirtySectionRefreshBudgetThisFrame(rendererBacklogSnapshot());
        MinecraftSectionRefreshOwner.FlushResult result =
                SECTION_REFRESHES.observePending(maxSections, FRAME_STATE.latest());
        TAKEOVER.recordSectionRefreshFlush(
                System.nanoTime() - start,
                before,
                result.pendingAfter()
        );
    }

    private static void enqueueNewlyVisibleChunkColumns(Set<ChunkKey> chunkKeys) {
        if (chunkKeys.isEmpty()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft == null ? null : minecraft.level;
        if (level == null) {
            for (ChunkKey chunkKey : chunkKeys) {
                RtForegroundAdmissionFlightRecorder.recordChunk(chunkKey, "visibleChunkRejected", "reason=noClientLevel");
            }
            return;
        }
        for (ChunkKey chunkKey : chunkKeys) {
            try {
                /* ClientLevel.hasChunk() is unconditional in 26.2; do not capture its empty placeholder. */
                LevelChunk chunk = level.getChunkSource().getChunk(
                        chunkKey.x(), chunkKey.z(), ChunkStatus.FULL, false
                );
                if (chunk != null) {
                    RtForegroundAdmissionFlightRecorder.recordChunk(chunkKey, "visibleChunkSource", "result=resident");
                    enqueueForegroundChunkReplacement(
                            chunkKey, chunk, false, TerrainIngressSource.FRUSTUM_DISCOVERY
                    );
                } else {
                    RtForegroundAdmissionFlightRecorder.recordChunk(chunkKey, "visibleChunkRejected", "reason=nullChunk");
                }
            } catch (RuntimeException | LinkageError throwable) {
                long count = HOOK_FAILURES.record();
                if (HOOK_FAILURES.shouldLog(count)) {
                    MCVulkanRT.LOGGER.warn(
                            "observation hook failed: hook=enqueueNewlyVisibleChunkColumns, chunk=({}, {}), failures={}",
                            chunkKey.x(),
                            chunkKey.z(),
                            count,
                            throwable
                    );
                }
            }
        }
    }

    /**
     * Keeps bridge extraction aligned with the immutable native successor and
     * its bounded source-preparation lookahead. MC can replace visibleSections
     * before that ticket is extracted; replacing it with the full moving
     * frustum would strand work and recreate render-distance-sized rescans.
     */
    private static void refreshRtSourcePreparationExtractionTarget() {
        EXTRACTION_TARGETS.publishSourcePreparation(
                rtSourcePreparationSectionKeys(),
                VISIBILITY_STATE.target(),
                RenderObservationRuntime::missingReusableForegroundSections,
                RenderObservationRuntime::enqueueNewlyVisibleChunkColumns
        );
    }

    private static Set<SectionKey> rtSourcePreparationSectionKeys() {
        try {
            return MCVulkanRT.rendererQueries().rtSourcePreparationSectionKeys();
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=rtSourcePreparationSectionKeys, failures={}",
                        count,
                        throwable
                );
            }
            return Set.of();
        }
    }

    private static Set<SectionKey> extractionTargetSectionKeys() {
        return extractionTarget().keys();
    }

    private static ExtractionTarget extractionTarget() {
        /*
         * The native generation is the sole extraction authority whenever it
         * exists. Before first RT presentation it is the frozen foreground
         * contract; merging a continually expanding Minecraft frustum here
         * turns that finite transaction back into a moving CPU/BLAS target and
         * starves its final sections. The visible target is only the bootstrap
         * fallback before the renderer has published a generation.
         */
        return EXTRACTION_TARGETS.effectiveTarget();
    }

    /**
     * Reuses the previous immutable ticket when its key and chunk lookup
     * content is unchanged. Identity is part of the worker completion
     * protocol, while equality remains the publication correctness contract.
     */
    static ExtractionTarget stableEffectiveExtractionTarget(
            ExtractionTarget previous,
            ExtractionTarget generation,
            ExtractionTarget visible
    ) {
        return MinecraftExtractionTargetOwner.stableEffectiveTarget(previous, generation, visible);
    }

    /**
     * Defines the worker-side admission contract in one place so tests can lock
     * the no-scan-before-ticket rule without creating Minecraft worker objects.
     */
    static boolean shouldExtractCompiledSectionSnapshot(SectionKey key, Set<SectionKey> extractionTicket) {
        return Objects.requireNonNull(extractionTicket, "extractionTicket")
                .contains(Objects.requireNonNull(key, "key"));
    }

    private static void classifyCompiledSnapshotPreflightRejection(
            SectionKey key,
            Set<SectionKey> extractionTicket
    ) {
        if (extractionTicket.isEmpty()) {
            TERRAIN_DIAGNOSTICS.recordCompiledPreflightRejection(
                    TerrainBridgeDiagnostics.CompiledPreflightRejection.EMPTY_TICKET,
                    key,
                    FRAME_STATE.latest().sequence(),
                    0
            );
            return;
        }
        if (VISIBILITY_STATE.target().keys().contains(key)) {
            TERRAIN_DIAGNOSTICS.recordCompiledPreflightRejection(
                    TerrainBridgeDiagnostics.CompiledPreflightRejection.VISIBLE,
                    key,
                    FRAME_STATE.latest().sequence(),
                    0
            );
            return;
        }
        if (TERRAIN_RESIDENCY.snapshot().residentChunks().contains(key.chunkKey())) {
            TERRAIN_DIAGNOSTICS.recordCompiledPreflightRejection(
                    TerrainBridgeDiagnostics.CompiledPreflightRejection.RESIDENT,
                    key,
                    FRAME_STATE.latest().sequence(),
                    0
            );
        } else {
            TERRAIN_DIAGNOSTICS.recordCompiledPreflightRejection(
                    TerrainBridgeDiagnostics.CompiledPreflightRejection.OUTSIDE_RT_RANGE,
                    key,
                    FRAME_STATE.latest().sequence(),
                    0
            );
        }
        RendererFrameState frameState = FRAME_STATE.latest();
        if (frameState.valid()) {
            int cameraChunkX = blockToSectionCoord(frameState.cameraX());
            int cameraChunkZ = blockToSectionCoord(frameState.cameraZ());
            long distance = Math.max(
                    Math.abs((long) key.x() - cameraChunkX),
                    Math.abs((long) key.z() - cameraChunkZ)
            );
            TERRAIN_DIAGNOSTICS.recordCompiledPreflightRejection(
                    TerrainBridgeDiagnostics.CompiledPreflightRejection.MAX_CHUNK_CHEBYSHEV,
                    key,
                    frameState.sequence(),
                    Math.toIntExact(Math.min(Integer.MAX_VALUE, distance))
            );
        }
    }

    /**
     * Builds the lookup used by the foreground fallback once per batch.  The
     * prior nested scan was correct but repeatedly visited the complete 32-view
     * target for every pending chunk, adding avoidable render-thread work.
     */
    static Map<ChunkKey, Set<SectionKey>> targetSectionsByChunk(Set<SectionKey> extractionTargetKeys) {
        Objects.requireNonNull(extractionTargetKeys, "extractionTargetKeys");
        Map<ChunkKey, Set<SectionKey>> grouped = new LinkedHashMap<>();
        for (SectionKey key : extractionTargetKeys) {
            grouped.computeIfAbsent(key.chunkKey(), ignored -> new LinkedHashSet<>()).add(key);
        }
        Map<ChunkKey, Set<SectionKey>> immutable = new LinkedHashMap<>(grouped.size());
        for (Map.Entry<ChunkKey, Set<SectionKey>> entry : grouped.entrySet()) {
            immutable.put(entry.getKey(), Set.copyOf(entry.getValue()));
        }
        return Map.copyOf(immutable);
    }

    /**
     * Immutable ticket and chunk-column lookup published as one generation-consistent value.
     *
     * <p>The visible, build-generation and effective tickets are different
     * ownership concepts, but equal coverage must not allocate three separate
     * key sets and column maps.  This is the RT equivalent of UE's persistent
     * GPUScene primitive index: publish a new immutable payload only for an
     * actual coverage delta, and preserve unchanged per-column payloads.</p>
     */
    private static Set<ChunkKey> extractionTargetChunkColumns() {
        /* ExtractionTarget already freezes this index with the section ticket. */
        return extractionTarget().sectionsByChunk().keySet();
    }

    static Set<ChunkKey> newlyVisibleChunkColumns(
            Set<SectionKey> previousVisibleSectionKeys,
            Set<SectionKey> nextVisibleSectionKeys
    ) {
        Objects.requireNonNull(previousVisibleSectionKeys, "previousVisibleSectionKeys");
        Objects.requireNonNull(nextVisibleSectionKeys, "nextVisibleSectionKeys");
        Set<SectionKey> enteredVisibleSectionKeys = new HashSet<>(nextVisibleSectionKeys);
        enteredVisibleSectionKeys.removeAll(previousVisibleSectionKeys);
        return ChunkColumnAdmission.visibleColumns(enteredVisibleSectionKeys);
    }

    private static void enqueueForegroundChunkReplacement(
            ChunkKey chunkKey,
            LevelChunk chunk,
            boolean contentChanged,
            int pendingSourceFlags
    ) {
        CHUNK_ADMISSION.admit(chunkKey, chunk, contentChanged, pendingSourceFlags);
    }

    /**
     * Pure section-ticket contract used by smoke and tests: partial vertical
     * column residency is never complete foreground source coverage.
     */
    static boolean hasCompleteForegroundSourceCoverage(
            Set<SectionKey> requestedSectionKeys,
            Set<SectionKey> residentSectionKeys
    ) {
        Objects.requireNonNull(requestedSectionKeys, "requestedSectionKeys");
        Objects.requireNonNull(residentSectionKeys, "residentSectionKeys");
        return !requestedSectionKeys.isEmpty() && residentSectionKeys.containsAll(requestedSectionKeys);
    }

    static boolean hasCompleteForegroundReuseCoverage(
            Set<SectionKey> requestedSectionKeys,
            Set<SectionKey> residentSourceSections,
            Set<SectionKey> retainedRendererOutputSections
    ) {
        return hasCompleteForegroundSourceCoverage(requestedSectionKeys, residentSourceSections)
                || hasCompleteForegroundSourceCoverage(requestedSectionKeys, retainedRendererOutputSections);
    }

    private static void refreshResidentChunkWindow(RendererFrameState frameState) {
        if (frameState == null || !frameState.valid()) {
            return;
        }
        Set<ChunkKey> admittedDeferredChunks = ChunkColumnAdmission.foregroundColumnsAfterCameraAvailable(
                CHUNK_INGRESS.unclassifiedKeys(),
                VISIBILITY_STATE.chunkColumns(),
                frameState
        );
        CHUNK_FLUSH_TRANSACTIONS.classifyDeferred(
                admittedDeferredChunks,
                admittedDeferredChunks,
                frameState,
                RenderObservationRuntime::enqueueForegroundChunkReplacement
        );
        ChunkKey cameraChunk = new ChunkKey(
                blockToChunkCoord(frameState.cameraX()),
                blockToChunkCoord(frameState.cameraZ())
        );
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft == null ? null : minecraft.level;
        if (level == null) {
            return;
        }

        int requestedRadius = minecraft.options == null
                ? MinecraftRenderDistancePolicy.DEFAULT_RENDER_DISTANCE_CHUNKS
                : Math.max(1, minecraft.options.renderDistance().get());
        ExtractionTarget target = extractionTarget();
        RESIDENT_WINDOWS.refresh(
                cameraChunk,
                requestedRadius,
                VISIBILITY_STATE.chunkColumns(),
                target.sectionsByChunk().keySet(),
                key -> level.getChunkSource().getChunk(key.x(), key.z(), ChunkStatus.FULL, false),
                MCVulkanRT.sceneObservations()
        );
        /*
         * Presentation can advance to the next bounded successor while the
         * player and cache window remain stationary. Polling the immutable
         * generation here publishes that new extraction ticket on the next
         * frame; a residency delta still reaches Core first in the block above.
         */
        refreshRtSourcePreparationExtractionTarget();
    }

    private static void recordResidentWindowLookupFailure(ChunkKey key, Throwable throwable) {
        long count = HOOK_FAILURES.record();
        if (HOOK_FAILURES.shouldLog(count)) {
            MCVulkanRT.LOGGER.warn(
                    "observation hook failed: hook=refreshResidentChunkWindow, chunk=({}, {}), failures={}",
                    key.x(), key.z(), count, throwable
            );
        }
    }

    /** Records the server-authoritative cache center after vanilla has applied its packet. */
    public static void clientChunkCacheCenterUpdated(int chunkX, int chunkZ) {
        RESIDENT_WINDOW.updateClientCacheCenter(new ChunkKey(chunkX, chunkZ));
    }

    /** Records the server-authoritative cache radius after vanilla has resized storage. */
    public static void clientChunkCacheRadiusUpdated(int radius) {
        if (radius < 1) {
            throw new IllegalArgumentException("client chunk cache radius must be positive");
        }
        RESIDENT_WINDOW.updateClientCacheRadius(radius);
    }

    static MinecraftResidentWindowState.ClientChunkCacheWindow clientChunkCacheWindowSnapshot() {
        return RESIDENT_WINDOW.clientCacheWindow();
    }

    public static BridgeOwnershipSnapshot bridgeOwnershipSnapshot() {
        Set<ChunkKey> visible = VISIBILITY_STATE.chunkColumns();
        TerrainResidencySnapshot terrainResidency = TERRAIN_RESIDENCY.snapshot();
        Set<ChunkKey> resident = terrainResidency.residentChunks();
        TerrainIngressOwnership.Snapshot ownership = TERRAIN_OWNERSHIP.snapshot();
        return new BridgeOwnershipSnapshot(
                visible.size(),
                resident.size(),
                residentOnlyChunkCount(terrainResidency, visible),
                CHUNK_INGRESS.snapshot().snapshottedChunks(),
                CHUNK_INGRESS.snapshot().backgroundInvalidations(),
                CHUNK_INGRESS.foreground().pendingChunks(),
                CHUNK_INGRESS.resident().pendingChunks(),
                CHUNK_INGRESS.unclassified().pendingChunks(),
                SOURCE_ADMISSION.pendingRefreshes().pendingSections(),
                RESIDENT_WINDOW.snapshot(),
                CHUNK_INGRESS.backgroundPacketInvalidations(),
                CHUNK_INGRESS.backgroundDeferredInvalidations(),
                ownership.firstAdmissions(),
                ownership.contentAdmissions(),
                ownership.reextractAfterEviction(),
                ownership.sourceReuses(),
                ownership.bootstrapPinClears(),
                ownership.lightRefreshesCoveredByChunk()
        );
    }

    /**
     * Transfers coherent, immutable evidence at an outer-frame boundary. The
     * hook retains queue ownership; the renderer only receives values for
     * diagnostics, so neither side can mutate the other's lifecycle state.
     */
    private static RtTakeoverBridgeTelemetry.OwnershipSnapshot takeoverOwnershipSnapshot() {
        BridgeOwnershipSnapshot ownership = bridgeOwnershipSnapshot();
        MinecraftResidentWindowState.ResidentWindowSnapshot residentWindow = ownership.residentWindow();
        return new RtTakeoverBridgeTelemetry.OwnershipSnapshot(
                        ownership.visibleChunks(),
                        ownership.residentChunks(),
                        ownership.residentOnlyChunks(),
                        ownership.snapshottedChunks(),
                        ownership.backgroundInvalidationKeys(),
                        ownership.pendingForegroundChunks(),
                        ownership.pendingResidentChunks(),
                        ownership.pendingUnclassifiedChunks(),
                        ownership.pendingSectionRefreshes(),
                        new RtTakeoverBridgeTelemetry.ResidentWindowSnapshot(
                                residentWindow.scannedLoadedChunks(),
                                residentWindow.visibleChunks(),
                                residentWindow.residentOnlyChunks(),
                                residentWindow.enteredChunks(),
                                residentWindow.leftChunks(),
                                residentWindow.newlyQueuedResidentChunks(),
                                residentWindow.requestedRadius(),
                                residentWindow.cacheWindowKnown(),
                                residentWindow.cacheRadius(),
                                residentWindow.cacheCenterDeltaX(),
                                residentWindow.cacheCenterDeltaZ()
                        ),
                        ownership.backgroundPacketInvalidations(),
                        ownership.backgroundDeferredInvalidations(),
                        ownership.foregroundFirstAdmissions(),
                        ownership.foregroundContentAdmissions(),
                        ownership.foregroundReextractAfterEviction(),
                        ownership.foregroundSourceReuses(),
                        ownership.bootstrapPinClears(),
                        ownership.lightRefreshesCoveredByPendingChunkSnapshots()
        );
    }

    private static TerrainBridgeDiagnostics.AdmissionTotals terrainAdmissionTotals() {
        TerrainIngressOwnership.Snapshot ownership = TERRAIN_OWNERSHIP.snapshot();
        return new TerrainBridgeDiagnostics.AdmissionTotals(
                ownership.firstAdmissions(),
                ownership.contentAdmissions(),
                ownership.reextractAfterEviction(),
                ownership.sourceReuses(),
                ownership.residentPromotions()
        );
    }

    private static int residentOnlyChunkCount(
            TerrainResidencySnapshot terrainResidency,
            Set<ChunkKey> visibleChunkKeys
    ) {
        Objects.requireNonNull(terrainResidency, "terrainResidency");
        Objects.requireNonNull(visibleChunkKeys, "visibleChunkKeys");
        return RESIDENT_WINDOW.residentOnlyChunkCount(terrainResidency, visibleChunkKeys);
    }

    private static void prewarmLoadingTerrain(boolean loadingScreenActive) {
        if (!loadingScreenActive || !renderReplacementBootstrapPending()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            return;
        }
        ChunkKey playerChunk = new ChunkKey(
                blockToChunkCoord(minecraft.player.getX()),
                blockToChunkCoord(minecraft.player.getZ())
        );
        Set<ChunkKey> bootstrapForegroundKeys = ChunkColumnAdmission.bootstrapForegroundColumnsAround(
                CHUNK_INGRESS.unclassifiedKeys(),
                playerChunk
        );
        CHUNK_FLUSH_TRANSACTIONS.classifyDeferred(
                bootstrapForegroundKeys,
                bootstrapForegroundKeys,
                RendererFrameState.unavailable(),
                RenderObservationRuntime::enqueueForegroundChunkReplacement
        );
        flushPendingChunkReplacements(true);
        flushPendingSectionRefreshes();
    }

    private static void addSnapshottedChunkKey(ChunkKey chunkKey) {
        CHUNK_INGRESS.markSnapshotted(chunkKey);
    }

    private static void removeSnapshottedChunkKey(ChunkKey chunkKey) {
        CHUNK_INGRESS.removeSnapshotted(chunkKey);
    }

    private static void markBackgroundChunkInvalidation(ChunkKey chunkKey, boolean deferred) {
        CHUNK_INGRESS.markBackgroundInvalidation(Objects.requireNonNull(chunkKey, "chunkKey"), deferred);
    }

    private static void recordPacketGeneration(ChunkKey chunkKey) {
        CHUNK_INGRESS.recordPacket(Objects.requireNonNull(chunkKey, "chunkKey"));
        if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            TERRAIN_DIAGNOSTICS.recordPacketIngress();
        }
    }

    /**
     * Marks the point at which a packet generation becomes renderer work. A
     * repeated generation is valid to observe but must never be mistaken for
     * proof of fresh chunk content during smoke root-cause analysis.
     */
    private static void recordForegroundPacketAdmission(ChunkKey chunkKey) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        PacketAdmissionKind kind = switch (CHUNK_INGRESS.recordForegroundPacketAdmission(chunkKey)) {
            case MISSING -> PacketAdmissionKind.MISSING;
            case FRESH -> PacketAdmissionKind.FRESH;
            case DUPLICATE -> PacketAdmissionKind.DUPLICATE;
        };
        TERRAIN_DIAGNOSTICS.recordPacketAdmission(kind);
    }

    static PacketAdmissionKind classifyPacketAdmission(Long generation, Long previouslyAdmittedGeneration) {
        if (generation == null) {
            return PacketAdmissionKind.MISSING;
        }
        return previouslyAdmittedGeneration == null || generation.longValue() > previouslyAdmittedGeneration.longValue()
                ? PacketAdmissionKind.FRESH
                : PacketAdmissionKind.DUPLICATE;
    }


    private static boolean consumeBackgroundChunkInvalidation(ChunkKey chunkKey) {
        return CHUNK_INGRESS.consumeBackgroundInvalidation(chunkKey);
    }

    private static void removeBackgroundChunkInvalidation(ChunkKey chunkKey) {
        CHUNK_INGRESS.removeBackgroundInvalidation(chunkKey);
    }

    private static boolean hasResidentChunkSource(ChunkKey chunkKey) {
        try {
            return MCVulkanRT.rendererQueries().hasResidentChunkSource(chunkKey);
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=hasResidentChunkSource, chunk=({}, {}), failures={}",
                        chunkKey.x(),
                        chunkKey.z(),
                        count,
                        throwable
                );
            }
            return false;
        }
    }

    private static Set<SectionKey> missingResidentSectionSources(Set<SectionKey> keys) {
        if (keys.isEmpty()) {
            return Set.of();
        }
        try {
            return Objects.requireNonNull(
                    MCVulkanRT.rendererQueries().missingResidentSectionSources(keys),
                    "missing resident section sources"
            );
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=missingResidentSectionSources, requestedSections={}, failures={}",
                        keys.size(),
                        count,
                        throwable
                );
            }
            /* A failed ownership query must schedule source recovery, never suppress it. */
            return Set.copyOf(keys);
        }
    }

    private static Set<SectionKey> missingReusableForegroundSections(Set<SectionKey> keys) {
        if (keys.isEmpty()) {
            return Set.of();
        }
        try {
            return Objects.requireNonNull(
                    MCVulkanRT.rendererQueries().missingReusableForegroundSections(keys),
                    "missing reusable foreground sections"
            );
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=missingReusableForegroundSections, requestedSections={}, failures={}",
                        keys.size(),
                        count,
                        throwable
                );
            }
            /* Failure must request recovery, never suppress a genuinely missing section. */
            return Set.copyOf(keys);
        }
    }

    private static boolean allResidentSectionSources(Set<SectionKey> keys) {
        if (keys.isEmpty()) {
            return false;
        }
        try {
            return MCVulkanRT.rendererQueries().hasResidentSectionSources(keys);
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=allResidentSectionSources, requestedSections={}, failures={}",
                        keys.size(),
                        count,
                        throwable
                );
            }
            return false;
        }
    }

    private static ForegroundReuseCoverage foregroundReuseCoverage(Set<SectionKey> keys) {
        if (keys.isEmpty()) {
            return ForegroundReuseCoverage.NONE;
        }
        try {
            return MCVulkanRT.rendererQueries().foregroundReuseCoverage(keys);
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=foregroundReuseCoverage, requestedSections={}, failures={}",
                        keys.size(),
                        count,
                        throwable
                );
            }
            return ForegroundReuseCoverage.NONE;
        }
    }

    private static int maxChunkSnapshotsPerFrame() {
        return positiveIntProperty(MAX_CHUNK_SNAPSHOTS_PER_FRAME_PROPERTY, DEFAULT_MAX_CHUNK_SNAPSHOTS_PER_FRAME);
    }

    private static long maxChunkFlushMicrosPerFrame() {
        return positiveLongProperty(
                MAX_CHUNK_FLUSH_MICROS_PER_FRAME_PROPERTY,
                DEFAULT_MAX_CHUNK_FLUSH_MICROS_PER_FRAME
        );
    }

    private static long maxDirtySectionFlushMicrosPerFrame() {
        return positiveLongProperty(
                MAX_DIRTY_SECTION_FLUSH_MICROS_PER_FRAME_PROPERTY,
                DEFAULT_MAX_DIRTY_SECTION_FLUSH_MICROS_PER_FRAME
        );
    }

    private static long flushDeadlineNanos(long budgetMicros) {
        long now = System.nanoTime();
        long budgetNanos = Math.multiplyExact(Math.min(budgetMicros, Long.MAX_VALUE / 1_000L), 1_000L);
        long deadline = now + budgetNanos;
        return deadline < now ? Long.MAX_VALUE : deadline;
    }

    static int chunkSnapshotBudgetThisFrame(RendererUpdateLoop.BacklogSnapshot backlog) {
        return chunkSnapshotBudgetThisFrame(backlog, false);
    }

    /**
     * Reserves a finite dense-source runway in front of the CPU mesh lane.
     *
     * <p>CompiledSectionSnapshotInbox and RendererPendingSceneWork used to be individually
     * bounded/unbounded stages with a wholesale transfer between them. Under streaming load that
     * transfer accumulated over a thousand dense section graphs even though the CPU lane could
     * accept only four per frame. Keep at most two submission windows queued; interactive block
     * mutations use their separate source lane and do not consume this budget.</p>
     */
    static int compiledSnapshotDrainBudget(
            RendererUpdateLoop.BacklogSnapshot backlog,
            boolean bootstrapPending
    ) {
        RendererUpdateLoop.BacklogSnapshot effective =
                backlog == null ? RendererUpdateLoop.BacklogSnapshot.empty() : backlog;
        if (effective.isCpuBackpressured()) {
            return 0;
        }
        int perFrame = bootstrapPending
                ? effective.maxSectionSnapshotsPerFrame()
                : effective.adaptiveSectionSnapshotsPerFrame();
        long runway = Math.multiplyExact((long) perFrame, 2L);
        long available = runway - effective.pendingSceneSections();
        if (available <= 0L) {
            return 0;
        }
        return (int) Math.min(perFrame, available);
    }

    static int chunkSnapshotBudgetThisFrame(
            RendererUpdateLoop.BacklogSnapshot backlog,
            boolean loadingScreenActive
    ) {
        RendererUpdateLoop.BacklogSnapshot effectiveBacklog =
                backlog == null ? RendererUpdateLoop.BacklogSnapshot.empty() : backlog;
        int maxChunks = loadingScreenActive
                ? Math.max(DEFAULT_LOADING_MAX_CHUNK_SNAPSHOTS_PER_FRAME, maxChunkSnapshotsPerFrame())
                : maxChunkSnapshotsPerFrame();
        if (loadingScreenActive) {
            return maxChunks;
        }
        if (maxChunks <= 1) {
            return 1;
        }
        if (effectiveBacklog.isCpuBackpressured()) {
            return 1;
        }
        if (effectiveBacklog.hasLargeSceneBacklog()) {
            return Math.max(1, maxChunks / 4);
        }
        if (effectiveBacklog.pendingSceneSections() >= effectiveBacklog.adaptiveSectionSnapshotsPerFrame() * 2L) {
            return Math.max(1, maxChunks / 2);
        }
        return maxChunks;
    }

    private static boolean levelLoadingScreenActive() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.gui.screen() instanceof LevelLoadingScreen;
    }

    private static boolean renderReplacementBootstrapPending() {
        try {
            return !MCVulkanRT.rendererQueries().hasCommittedRenderReplacementFrame();
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=renderReplacementBootstrapPending, failures={}",
                        count,
                        throwable
                );
            }
            return false;
        }
    }

    private static Set<SectionKey> bootstrapForegroundSectionKeys() {
        try {
            return MCVulkanRT.rendererQueries().bootstrapForegroundSectionKeys();
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=bootstrapForegroundSectionKeys, failures={}",
                        count,
                        throwable
                );
            }
            return Set.of();
        }
    }

    static int foregroundChunkSnapshotBudget(
            int boundedFrameBudget,
            boolean bootstrapIngestionActive,
            Set<SectionKey> frozenForegroundSectionKeys
    ) {
        if (boundedFrameBudget <= 0) {
            throw new IllegalArgumentException("boundedFrameBudget must be positive");
        }
        Objects.requireNonNull(frozenForegroundSectionKeys, "frozenForegroundSectionKeys");
        /*
         * First-front source copies are subject to the same bounded admission
         * rate as steady-state updates.  A partial worker-published front is
         * valid; a 24-section render-thread transaction is not.
         */
        return boundedFrameBudget;
    }

    /**
     * High-throughput terrain extraction is permitted only before a complete RT
     * front has committed. Vanilla may keep LevelLoadingScreen visible after that
     * point, but it must not reactivate bootstrap work on Minecraft's render thread.
     */
    static boolean bootstrapIngestionActive(boolean completeRtFrontCommitted) {
        return !completeRtFrontCommitted;
    }

    static boolean shouldPumpLoadingBootstrap(boolean loadingScreenActive, boolean bootstrapPending) {
        return loadingScreenActive && bootstrapPending;
    }

    static int dirtySectionRefreshBudgetThisFrame(RendererUpdateLoop.BacklogSnapshot backlog) {
        RendererUpdateLoop.BacklogSnapshot effectiveBacklog =
                backlog == null ? RendererUpdateLoop.BacklogSnapshot.empty() : backlog;
        int maxSections = positiveIntProperty(
                MAX_DIRTY_SECTION_REFRESHES_PER_FRAME_PROPERTY,
                DEFAULT_MAX_DIRTY_SECTION_REFRESHES_PER_FRAME
        );
        if (maxSections <= 1) {
            return 1;
        }
        /*
         * Dirty section refreshes carry the Minecraft-side truth for lighting,
         * fluid overlays, and neighbor-dependent faces. Treating them as optional
         * under renderer backlog leaves RT with stale material/light records right
         * where the player is editing the world. This mirrors UE5 GPUScene's dirty
         * upload contract: under pressure the budget shrinks, but visible dirty
         * records still make forward progress every frame.
         */
        if (CHUNK_INGRESS.foreground().pendingChunks() > 0 || effectiveBacklog.isCpuBackpressured()) {
            return 1;
        }
        if (effectiveBacklog.hasLargeSceneBacklog()) {
            return Math.max(1, maxSections / 4);
        }
        if (effectiveBacklog.hasPendingRendererWork()) {
            return Math.max(1, maxSections / 2);
        }
        return maxSections;
    }

    private static void enqueueSectionRefreshWithNeighbors(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    enqueueSectionRefresh(
                            level,
                            sectionX + dx,
                            sectionY + dy,
                            sectionZ + dz,
                            SceneUpdateBatch.sourceFlagsForRenderDirty()
                    );
                }
            }
        }
    }

    private static void enqueueBlockMutationRefresh(ClientLevel level, SectionKey key) {
        enqueueSectionRefresh(
                level,
                key.x(),
                key.y(),
                key.z(),
                SceneUpdateBatch.sourceFlagsForBlockMutation()
        );
    }

    static List<SectionKey> dirtySectionKeysForBlockMutation(BlockPos pos) {
        return MinecraftBlockMutationOwner.affectedSections(pos);
    }

    private static RendererUpdateLoop.BacklogSnapshot rendererBacklogSnapshot() {
        try {
            return MCVulkanRT.rendererQueries().rendererBacklogSnapshot();
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=rendererBacklogSnapshot, failures={}",
                        count,
                        throwable
                );
            }
            return RendererUpdateLoop.BacklogSnapshot.empty();
        }
    }

    private static void logCameraProbe(
            RendererFrameState frameState,
            CameraRenderState cameraRenderState,
            Matrix4fc levelModelViewMatrix
    ) {
        if (!Boolean.getBoolean(CAMERA_PROBE_ENABLED_PROPERTY)) {
            return;
        }
        long sequence = frameState.sequence();
        int interval = positiveIntProperty(CAMERA_PROBE_INTERVAL_PROPERTY, DEFAULT_CAMERA_PROBE_INTERVAL);
        if (sequence > 4L && sequence % interval != 0L) {
            return;
        }

        Matrix4fc viewRotationMatrix = cameraRenderState.viewRotationMatrix;
        String viewRotation = viewRotationMatrix == null
                ? "viewRotationMatrix=unavailable"
                : "viewRotationMatrix=["
                + viewRotationMatrix.m00() + ", " + viewRotationMatrix.m01() + ", " + viewRotationMatrix.m02() + "; "
                + viewRotationMatrix.m10() + ", " + viewRotationMatrix.m11() + ", " + viewRotationMatrix.m12() + "; "
                + viewRotationMatrix.m20() + ", " + viewRotationMatrix.m21() + ", " + viewRotationMatrix.m22() + "]";
        String levelModelView = levelModelViewMatrix == null
                ? "levelModelViewMatrix=unavailable"
                : "levelModelViewMatrix=["
                + levelModelViewMatrix.m00() + ", " + levelModelViewMatrix.m01() + ", " + levelModelViewMatrix.m02() + "; "
                + levelModelViewMatrix.m10() + ", " + levelModelViewMatrix.m11() + ", " + levelModelViewMatrix.m12() + "; "
                + levelModelViewMatrix.m20() + ", " + levelModelViewMatrix.m21() + ", " + levelModelViewMatrix.m22() + "]";
        MCVulkanRT.LOGGER.info(
                "camera probe {}, initialized={}, panoramic={}, cameraProjection=[{}, {}, {}, {}, {}, {}], {}, {}, {}",
                frameState.asLogFragment(),
                cameraRenderState.initialized,
                cameraRenderState.isPanoramicMode,
                frameState.projection00(),
                frameState.projection11(),
                frameState.projection22(),
                frameState.projection23(),
                frameState.projection32(),
                frameState.projection33(),
                levelModelView,
                viewRotation,
                rayProbeFragment(frameState)
        );
    }

    private static String rayProbeFragment(RendererFrameState frameState) {
        if (!frameState.valid()) {
            return "screenRays=unavailable";
        }

        CameraRayMath.RayScale rayScale =
                CameraRayMath.rayScale(frameState, frameState.targetWidth(), frameState.targetHeight());
        return "screenRays{" + rayScale.asLogFragment()
                + ", center=" + rayFragment(frameState, 0.0F, 0.0F, rayScale)
                + ", top=" + rayFragment(frameState, 0.0F, 1.0F, rayScale)
                + ", bottom=" + rayFragment(frameState, 0.0F, -1.0F, rayScale)
                + ", left=" + rayFragment(frameState, -1.0F, 0.0F, rayScale)
                + ", right=" + rayFragment(frameState, 1.0F, 0.0F, rayScale)
                + "}";
    }

    private static String rayFragment(
            RendererFrameState frameState,
            float ndcX,
            float ndcY,
            CameraRayMath.RayScale rayScale
    ) {
        return CameraRayMath.screenRay(frameState, ndcX, ndcY, rayScale).asLogFragment();
    }

    private static int positiveIntProperty(String name, int defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static long positiveLongProperty(String name, long defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(value.trim());
            return parsed > 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static String frameThrottleSummary(Minecraft minecraft) {
        if (minecraft == null) {
            return "frameThrottle{available=false, reason=minecraftUnavailable}";
        }
        FramerateLimitTracker tracker = minecraft.getFramerateLimitTracker();
        boolean iconified = minecraft.getWindow() != null && minecraft.getWindow().isIconified();
        return "frameThrottle{available=true"
                + ", reason=" + tracker.getThrottleReason()
                + ", limit=" + tracker.getFramerateLimit()
                + ", windowActive=" + minecraft.isWindowActive()
                + ", iconified=" + iconified
                + "}";
    }

    private static void invoke(String hookName, TelemetryCall call) {
        try {
            call.accept(MCVulkanRT.frameObservations());
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook={}, failures={}", hookName, count, throwable);
            }
        }
    }

    private static void queueWorldInvalidation(RendererWorldInvalidation invalidation) {
        TERRAIN_RESIDENCY.publishInvalidation(invalidation, MCVulkanRT.sceneObservations());
    }

    private static void invokeFrame(String hookName, FrameCall call) {
        try {
            call.accept(MCVulkanRT.frameObservations());
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook={}, failures={}", hookName, count, throwable);
            }
        }
    }

    @FunctionalInterface
    private interface TelemetryCall {
        void accept(RendererFrameObservationPort observation);
    }

    @FunctionalInterface
    private interface FrameCall {
        void accept(RendererFrameObservationPort observation);
    }

    record CameraBasis(Vector3f forward, Vector3f right, Vector3f up) {
        CameraBasis {
            if (forward == null || right == null || up == null) {
                throw new IllegalArgumentException("camera basis requires all axes");
            }
        }

        static CameraBasis fromOrientation(Quaternionfc orientation) {
            MinecraftCameraBasis basis = MinecraftCameraBasis.fromOrientation(orientation);
            return basis == null ? null : new CameraBasis(basis.forward(), basis.right(), basis.up());
        }
    }

    public record BridgeOwnershipSnapshot(
            int visibleChunks,
            int residentChunks,
            int residentOnlyChunks,
            int snapshottedChunks,
            int backgroundInvalidationKeys,
            int pendingForegroundChunks,
            int pendingResidentChunks,
            int pendingUnclassifiedChunks,
            int pendingSectionRefreshes,
            MinecraftResidentWindowState.ResidentWindowSnapshot residentWindow,
            long backgroundPacketInvalidations,
            long backgroundDeferredInvalidations,
            long foregroundFirstAdmissions,
            long foregroundContentAdmissions,
            long foregroundReextractAfterEviction,
            long foregroundSourceReuses,
            long bootstrapPinClears,
            long lightRefreshesCoveredByPendingChunkSnapshots
    ) {
        public BridgeOwnershipSnapshot {
            residentWindow = Objects.requireNonNull(residentWindow, "residentWindow");
            if (visibleChunks < 0 || residentChunks < 0 || residentOnlyChunks < 0
                    || snapshottedChunks < 0 || backgroundInvalidationKeys < 0
                    || pendingForegroundChunks < 0 || pendingResidentChunks < 0
                    || pendingUnclassifiedChunks < 0 || pendingSectionRefreshes < 0
                    || backgroundPacketInvalidations < 0L || backgroundDeferredInvalidations < 0L
                    || foregroundFirstAdmissions < 0L || foregroundContentAdmissions < 0L
                    || foregroundReextractAfterEviction < 0L || foregroundSourceReuses < 0L
                    || bootstrapPinClears < 0L || lightRefreshesCoveredByPendingChunkSnapshots < 0L) {
                throw new IllegalArgumentException("bridge ownership counters must not be negative");
            }
        }

        public String asLogFragment() {
            SectionSourcePageCache.Stats sourcePages = CompactSectionRenderRegion.sourcePageCacheStats();
            return "bridgeOwnership{visibleChunks=" + visibleChunks
                    + ", residentChunks=" + residentChunks
                    + ", residentOnlyChunks=" + residentOnlyChunks
                    + ", snapshottedChunks=" + snapshottedChunks
                    + ", backgroundInvalidationKeys=" + backgroundInvalidationKeys
                    + ", pendingForegroundChunks=" + pendingForegroundChunks
                    + ", pendingResidentChunks=" + pendingResidentChunks
                    + ", pendingUnclassifiedChunks=" + pendingUnclassifiedChunks
                    + ", pendingSectionRefreshes=" + pendingSectionRefreshes
                    + ", lastScan=loaded:" + residentWindow.scannedLoadedChunks()
                    + ",visible:" + residentWindow.visibleChunks()
                    + ",residentOnly:" + residentWindow.residentOnlyChunks()
                    + ",entered:" + residentWindow.enteredChunks()
                    + ",left:" + residentWindow.leftChunks()
                    + ",queuedResident:" + residentWindow.newlyQueuedResidentChunks()
                    + ", admissions=backgroundPacket:" + backgroundPacketInvalidations
                    + ",backgroundDeferred:" + backgroundDeferredInvalidations
                    + ",foregroundFirst:" + foregroundFirstAdmissions
                    + ",foregroundContent:" + foregroundContentAdmissions
                    + ",foregroundAfterEviction:" + foregroundReextractAfterEviction
                    + ",foregroundReuse:" + foregroundSourceReuses
                    + ",bootstrapPinClears:" + bootstrapPinClears
                    + ",lightRefreshesCoveredByChunk:" + lightRefreshesCoveredByPendingChunkSnapshots
                    + ',' + sourcePages.asLogFragment()
                    + ',' + VanillaMaterialExtractor.positionedModelSelectionCacheSummary()
                    + "}";
        }
    }

    private static int blockToChunkCoord(double blockCoordinate) {
        return MinecraftSectionCoordinates.chunk(blockCoordinate);
    }

    private static int blockToSectionCoord(double blockCoordinate) {
        return MinecraftSectionCoordinates.section(blockCoordinate);
    }

    private static int blockToSectionCoord(long blockCoordinate) {
        return MinecraftSectionCoordinates.section(blockCoordinate);
    }
}
