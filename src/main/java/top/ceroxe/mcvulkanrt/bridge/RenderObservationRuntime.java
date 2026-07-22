package top.ceroxe.mcvulkanrt.bridge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.MeshData;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import com.mojang.blaze3d.platform.FramerateLimitTracker;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionMesh;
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
import top.ceroxe.mcvulkanrt.renderer.RendererSceneObservationPort;
import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtForegroundAdmissionFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtFirstFrontCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtSceneCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverBridgeTelemetry;
import top.ceroxe.mcvulkanrt.renderer.diagnostics.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.RtSectionGeometryParityRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTrace;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionRenderTraceRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.TerrainResidencySnapshot;

import java.util.ArrayList;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.concurrent.ConcurrentHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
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
    private static final int PENDING_CHUNK_SOURCE_PACKET = 1;
    private static final int PENDING_CHUNK_SOURCE_FRUSTUM_DISCOVERY = 1 << 1;
    private static final int PENDING_CHUNK_SOURCE_DEFERRED_PACKET = 1 << 2;
    private static final int PENDING_CHUNK_SOURCE_UNKNOWN = 1 << 3;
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
    private static final AtomicLong backgroundPacketInvalidations = new AtomicLong();
    private static final AtomicLong backgroundDeferredInvalidations = new AtomicLong();
    /* Packet ingress and foreground admission are separate timelines. */
    private static final AtomicLong nextPacketGeneration = new AtomicLong();
    private static final ConcurrentHashMap<ChunkKey, Long> latestPacketGenerationByChunk =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ChunkKey, Long> admittedPacketGenerationByChunk =
            new ConcurrentHashMap<>();
    private static final TerrainIngressOwnership TERRAIN_OWNERSHIP = new TerrainIngressOwnership();
    private static final VanillaWorldFrameGraphTiming VANILLA_WORLD_FRAME_GRAPH_TIMING =
            new VanillaWorldFrameGraphTiming();
    private static final AtomicReference<ResidentWindowSnapshot> RESIDENT_WINDOW_SNAPSHOT =
            new AtomicReference<>(ResidentWindowSnapshot.empty());
    private static final AtomicReference<ResidentOnlyChunkCountCache> RESIDENT_ONLY_CHUNK_COUNT_CACHE =
            new AtomicReference<>();
    /* Server packets, not the local Options slider, own this cache window. */
    private static final AtomicReference<ClientChunkCacheWindow> CLIENT_CHUNK_CACHE_WINDOW =
            new AtomicReference<>(ClientChunkCacheWindow.empty());
    private static final AtomicReference<ExtractionTarget> VISIBLE_SECTION_TARGET =
            new AtomicReference<>(ExtractionTarget.empty());
    /* Immutable renderer-owned extraction transaction, distinct from the MC frustum. */
    private static final AtomicReference<ExtractionTarget> RT_SOURCE_PREPARATION_TARGET =
            new AtomicReference<>(ExtractionTarget.empty());
    /*
     * The compiler worker and render-thread inbox drain must observe the same
     * immutable ticket. Rebuilding an equal union on every read makes object
     * identity churn look like a scene-generation change, so a completed
     * worker snapshot is needlessly treated as stale and the render thread
     * falls back to a second voxel scan.
     */
    private static final AtomicReference<ExtractionTarget> EFFECTIVE_EXTRACTION_TARGET =
            new AtomicReference<>(ExtractionTarget.empty());
    /* Bounded, camera-prioritized source production ticket for this extraction frame. */
    private static final AtomicReference<Set<SectionKey>> IMMUTABLE_SOURCE_ADMISSION_TARGET =
            new AtomicReference<>(Set.of());
    private static final AtomicReference<Set<ChunkKey>> VISIBLE_CHUNK_KEYS =
            new AtomicReference<>(Set.of());
    private static final AtomicLong lastImmutableSourceRequestFrame = new AtomicLong(Long.MIN_VALUE);
    private static final AtomicLong nextSourceRecoveryDiagnosticNanos = new AtomicLong();
    private static final int MAX_VISIBLE_SOURCE_DIRTY_REQUESTS_PER_FRAME = 16;
    /*
     * Packet/drop notifications are the cheap steady-state source of truth.
     * The cache probe closes the gap when a packet was observed before a mixin
     * became active (or an injected packet callback is unavailable). It probes
     * only newly-entered camera columns after the initial window, so player
     * motion never turns into a full 65x65 cache walk every render frame.
     */
    private static final TerrainResidencyCoordinator TERRAIN_RESIDENCY = new TerrainResidencyCoordinator();
    /*
     * Packet ingress is an append-heavy dirty stream. Keep its producer side
     * O(1), like UE5's persistent primitive dirty list, and materialize an
     * immutable view only at a diagnostics/publication boundary. Copy-on-write
     * sets here used to rebuild thousands of ChunkKeys for every packet.
     */
    private static final ChunkKeyIndex SNAPSHOTTED_CHUNK_KEYS = new ChunkKeyIndex();
    private static final ChunkKeyIndex BACKGROUND_CHUNK_INVALIDATION_KEYS = new ChunkKeyIndex();
    private static final AtomicReference<ClientLevel> ACTIVE_LEVEL = new AtomicReference<>();
    private static final VisibleSectionsTiming VISIBLE_SECTIONS_TIMING = new VisibleSectionsTiming();
    private static final int VISIBLE_SECTION_DIAGNOSTIC_KEY_LIMIT = 8;
    private static final PackedSectionMembership.Builder VISIBLE_RAY_GEOMETRY_BUILDER =
            PackedSectionMembership.builder(16);
    private static final PackedSectionMembership.Builder IMMUTABLE_SOURCE_DRAIN_TARGET_BUILDER =
            PackedSectionMembership.builder(16);
    private static PackedSectionMembership immutableSourceDrainExtractionIdentity =
            PackedSectionMembership.empty();
    private static Set<SectionKey> immutableSourceDrainPendingIdentity = Set.of();
    private static PackedSectionMembership immutableSourceDrainPublication = PackedSectionMembership.empty();
    private static final LongOpenHashSet VISIBLE_DRAWABLE_MEMBERSHIP = new LongOpenHashSet(16);
    private static final long[] VISIBLE_UNCOMPILED_DIAGNOSTIC_NODES =
            new long[VISIBLE_SECTION_DIAGNOSTIC_KEY_LIMIT];
    private static final long[] VISIBLE_DRAWABLE_DIAGNOSTIC_NODES =
            new long[VISIBLE_SECTION_DIAGNOSTIC_KEY_LIMIT];
    private static VisibleSectionPublication lastVisibleSectionPublication = VisibleSectionPublication.empty();
    private static String lastVisibleSectionClassification = emptyVisibleSectionClassification();
    private static final ChunkSectionExtractor CHUNK_SECTION_EXTRACTOR = new ChunkSectionExtractor();
    private static final CompiledSectionSnapshotInbox COMPILED_SECTION_SNAPSHOT_INBOX =
            new CompiledSectionSnapshotInbox();
    private static final AsyncRtSectionSnapshotPipeline ASYNC_FALLBACK_SNAPSHOT_PIPELINE =
            new AsyncRtSectionSnapshotPipeline(CHUNK_SECTION_EXTRACTOR);
    private static final TerrainBridgeDiagnostics TERRAIN_DIAGNOSTICS = new TerrainBridgeDiagnostics(
            ASYNC_FALLBACK_SNAPSHOT_PIPELINE::exchangeTelemetry,
            RenderObservationRuntime::terrainAdmissionTotals
    );
    private static final CompiledSectionMeshDiagnostics COMPILED_MESH_DIAGNOSTICS =
            new CompiledSectionMeshDiagnostics(
                    TERRAIN_DIAGNOSTICS::workerSnapshot,
                    COMPILED_SECTION_SNAPSHOT_INBOX::pendingSnapshots
            );
    private static final PendingChunkReplacements<LevelChunk> PENDING_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final PendingChunkReplacements<LevelChunk> PENDING_RESIDENT_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final PendingChunkReplacements<LevelChunk> PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final PendingSectionRefreshes<LevelChunk> PENDING_SECTION_REFRESHES =
            new PendingSectionRefreshes<>();
    private static final RenderTakeoverBridgeOwner TAKEOVER = new RenderTakeoverBridgeOwner(
            HOOK_FAILURES,
            RenderObservationRuntime::takeoverOwnershipSnapshot
    );
    private static final RenderFrameStateOwner FRAME_STATE =
            new RenderFrameStateOwner(DISPATCH, RenderObservationRuntime::onFrameStateAccepted);

    RenderObservationRuntime() {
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
        Objects.requireNonNull(level, "level");
        ClientLevel previous = ACTIVE_LEVEL.getAndSet(level);
        if (previous == level) {
            return;
        }
        RendererClientLifecycle.resetWorld(level);
        resetObservedWorld("worldChanged");
    }

    /** Mirrors Minecraft's direct level-null teardown paths, which do not call setLevel. */
    public static void clientLevelCleared() {
        ACTIVE_LEVEL.set(null);
        RendererClientLifecycle.resetClient();
        resetObservedWorld("clientLevelCleared");
    }

    private static void resetObservedWorld(String lifecycleEdge) {
        FRAME_STATE.reset();
        FRAME_ENVIRONMENT.reset();
        VISIBLE_SECTION_TARGET.set(ExtractionTarget.empty());
        VISIBLE_RAY_GEOMETRY_BUILDER.reset(16);
        VISIBLE_DRAWABLE_MEMBERSHIP.clear();
        RT_SOURCE_PREPARATION_TARGET.set(ExtractionTarget.empty());
        EFFECTIVE_EXTRACTION_TARGET.set(ExtractionTarget.empty());
        IMMUTABLE_SOURCE_ADMISSION_TARGET.set(Set.of());
        VISIBLE_CHUNK_KEYS.set(Set.of());
        TERRAIN_RESIDENCY.clear();
        SNAPSHOTTED_CHUNK_KEYS.clear();
        BACKGROUND_CHUNK_INVALIDATION_KEYS.clear();
        latestPacketGenerationByChunk.clear();
        admittedPacketGenerationByChunk.clear();
        nextPacketGeneration.set(0L);
        PENDING_CHUNK_REPLACEMENTS.clear();
        PENDING_RESIDENT_CHUNK_REPLACEMENTS.clear();
        PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.clear();
        RESIDENT_WINDOW_SNAPSHOT.set(ResidentWindowSnapshot.empty());
        RESIDENT_ONLY_CHUNK_COUNT_CACHE.set(null);
        CLIENT_CHUNK_CACHE_WINDOW.set(ClientChunkCacheWindow.empty());
        PENDING_SECTION_REFRESHES.clear();
        resetImmutableSourceDrainPublication();
        COMPILED_SECTION_SNAPSHOT_INBOX.clear();
        ASYNC_FALLBACK_SNAPSHOT_PIPELINE.reset();
        lastVisibleSectionPublication = VisibleSectionPublication.empty();
        lastVisibleSectionClassification = emptyVisibleSectionClassification();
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
        invokeFrame(lifecycleEdge, RendererFrameObservationPort::onObservedWorldChanged);
    }

    public static void textureAnimationsTick() {
        try {
            VanillaMaterialExtractor.AnimationUpdate update = VanillaMaterialExtractor.advanceAnimations();
            if (update.changedTextures() > 0) {
                RendererClientLifecycle.observeTextureGenerations(update.changedTextureIds());
            }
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

    public static void frameThrottleState(Minecraft minecraft) {
        invoke("frameThrottleState", observation -> observation.onObservedFrameThrottleState(frameThrottleSummary(minecraft)));
    }

    public static void frameEnd() {
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FRAME_END_FLUSH);
        try {
            boolean bootstrapPending = renderReplacementBootstrapPending();
            flushCompiledForegroundSectionSnapshots(bootstrapPending);
            flushPendingChunkReplacements(bootstrapPending);
            if (!bootstrapPending) {
                flushPendingResidentChunkReplacements(false);
            }
            flushPendingSectionRefreshes();
        } finally {
            MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_END_FLUSH);
        }
        MinecraftRenderFrameTiming.beginStage(MinecraftRenderFrameTiming.Stage.FRAME_END_RT_CORE);
        try {
            TAKEOVER.publishCurrent();
            invokeFrame("frameEnd", renderer -> renderer.onObservedFrameEnd());
        } finally {
            MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_END_RT_CORE);
        }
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
        PackedSectionMembership target = immutableSourceDrainTarget(extractionTarget.membership());
        ASYNC_FALLBACK_SNAPSHOT_PIPELINE.reconcileTarget(target);
        RendererUpdateLoop.BacklogSnapshot backlog = rendererBacklogSnapshot();
        CompiledSectionSnapshotInbox.DrainResult drainResult = COMPILED_SECTION_SNAPSHOT_INBOX.drain(
                target,
                compiledSnapshotDrainBudget(backlog, bootstrapPending)
        );
        AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch asyncBatch =
                ASYNC_FALLBACK_SNAPSHOT_PIPELINE.drainForTarget(target);
        AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch asyncMutationBatch =
                ASYNC_FALLBACK_SNAPSHOT_PIPELINE.drainForSourceFlags(SceneUpdateBatch.SOURCE_BLOCK_MUTATION);
        Map<SectionKey, SectionVoxelSnapshot> asyncCompleted = mergeCompletedSnapshots(
                asyncBatch.snapshots(),
                asyncMutationBatch.snapshots()
        );
        Map<SectionKey, Integer> asyncSourceFlags = mergeSourceFlags(
                asyncBatch.sourceFlags(),
                asyncMutationBatch.sourceFlags()
        );
        Map<SectionKey, Long> asyncMutationGenerations = mergeMutationGenerations(
                asyncBatch.mutationGenerations(),
                asyncMutationBatch.mutationGenerations()
        );
        AsyncRtSectionSnapshotPipeline.FailedSourceBatch asyncFailed =
                ASYNC_FALLBACK_SNAPSHOT_PIPELINE.drainFailuresForTarget(target);
        LinkedHashMap<SectionKey, SectionVoxelSnapshot> mutationCompleted = new LinkedHashMap<>();
        LinkedHashMap<SectionKey, SectionVoxelSnapshot> streamingCompleted = new LinkedHashMap<>();
        for (Map.Entry<SectionKey, SectionVoxelSnapshot> entry : asyncCompleted.entrySet()) {
            int sourceFlags = asyncSourceFlags.getOrDefault(entry.getKey(), 0);
            if ((sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0) {
                mutationCompleted.put(entry.getKey(), entry.getValue());
            } else {
                streamingCompleted.put(entry.getKey(), entry.getValue());
            }
        }
        LinkedHashMap<SectionKey, SectionVoxelSnapshot> compiledCompleted =
                new LinkedHashMap<>(drainResult.accepted());
        /* The mutation-tagged immutable source is authoritative for a same-key duplicate. */
        mutationCompleted.keySet().forEach(compiledCompleted::remove);
        Map<SectionKey, SectionVoxelSnapshot> completed;
        if (streamingCompleted.isEmpty()) {
            completed = Map.copyOf(compiledCompleted);
        } else if (compiledCompleted.isEmpty()) {
            completed = Map.copyOf(streamingCompleted);
        } else {
            LinkedHashMap<SectionKey, SectionVoxelSnapshot> merged = new LinkedHashMap<>(streamingCompleted);
            /* Vanilla compiler output wins for a same-frame duplicate source. */
            merged.putAll(compiledCompleted);
            completed = Map.copyOf(merged);
        }
        TERRAIN_DIAGNOSTICS.recordSmokeCompiledInboxDrain(
                drainResult.examinedPending(),
                completed.size() + mutationCompleted.size(),
                drainResult.stalePending(),
                drainResult.pendingAfter()
        );
        if (completed.isEmpty() && mutationCompleted.isEmpty() && asyncFailed.failures().isEmpty()) {
            return;
        }
        for (Map.Entry<SectionKey, SectionVoxelSnapshot> entry : drainResult.accepted().entrySet()) {
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_INBOX_DRAINED,
                    SectionLifecycleFlightRecorder.SOURCE_FOREGROUND_COMPILED,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    entry.getValue(), -1L, -1L, -1L, 0, drainResult.pendingAfter(), 0L
            );
        }
        for (Map.Entry<SectionKey, SectionVoxelSnapshot> entry : asyncCompleted.entrySet()) {
            int sourceFlags = asyncSourceFlags.getOrDefault(entry.getKey(), 0);
            long mutationGeneration = asyncMutationGenerations.getOrDefault(entry.getKey(), 0L);
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_INBOX_DRAINED,
                    SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    entry.getValue(), -1L,
                    mutationGeneration > 0L ? mutationGeneration : -1L,
                    -1L,
                    sourceFlags, asyncCompleted.size(), 0L
            );
        }
        if (!mutationCompleted.isEmpty()) {
            mutateScene(ingress -> mutationCompleted.values().forEach(
                    ingress::onBlockMutationSectionSnapshot
            ));
            for (SectionVoxelSnapshot snapshot : mutationCompleted.values()) {
                long mutationGeneration = asyncMutationGenerations.getOrDefault(snapshot.key(), 0L);
                SectionLifecycleFlightRecorder.record(
                        SectionLifecycleFlightRecorder.STAGE_SCENE_PUBLISHED,
                        SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                        SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                        snapshot, -1L,
                        mutationGeneration > 0L ? mutationGeneration : -1L,
                        -1L,
                        SceneUpdateBatch.SOURCE_BLOCK_MUTATION,
                        mutationCompleted.size(), 0L
                );
            }
        }
        Map<ChunkKey, List<SectionVoxelSnapshot>> byChunk = new LinkedHashMap<>();
        for (SectionVoxelSnapshot snapshot : completed.values()) {
            byChunk.computeIfAbsent(snapshot.key().chunkKey(), ignored -> new ArrayList<>()).add(snapshot);
        }
        List<ChunkSnapshot> snapshots = new ArrayList<>(byChunk.size());
        for (Map.Entry<ChunkKey, List<SectionVoxelSnapshot>> entry : byChunk.entrySet()) {
            snapshots.add(new ChunkSnapshot(entry.getKey(), 0, entry.getValue()));
        }
        LinkedHashSet<SectionKey> publishedKeys = new LinkedHashSet<>(completed.keySet());
        if (!asyncFailed.failures().isEmpty()) {
            /* Worker failure is a retry condition, never permission for a full render-thread voxel scan. */
            Minecraft minecraft = Minecraft.getInstance();
            ClientLevel level = minecraft == null ? null : minecraft.level;
            if (level != null) {
                for (Map.Entry<SectionKey, AsyncRtSectionSnapshotPipeline.FailedSource> entry
                        : asyncFailed.failures().entrySet()) {
                    SectionKey key = entry.getKey();
                    AsyncRtSectionSnapshotPipeline.FailedSource failure = entry.getValue();
                    try {
                        LevelChunk chunk = level.getChunkSource().getChunk(
                                key.x(), key.z(), ChunkStatus.FULL, false
                        );
                        if (chunk == null) {
                            continue;
                        }
                        if (failure.mutationGeneration() > 0L) {
                            PENDING_SECTION_REFRESHES.restoreMutationGeneration(
                                    key,
                                    chunk,
                                    key.y(),
                                    failure.sourceFlags(),
                                    failure.mutationGeneration()
                            );
                        } else {
                            PENDING_CHUNK_REPLACEMENTS.enqueue(
                                    key.chunkKey(), chunk, true, PENDING_CHUNK_SOURCE_DEFERRED_PACKET
                            );
                        }
                        RtForegroundAdmissionFlightRecorder.recordSection(
                                key,
                                "asyncSnapshotWorkerFailure",
                                "action=" + (failure.mutationGeneration() > 0L
                                        ? "restoreMutationGeneration"
                                        : "requeueImmutableCapture")
                                        + ", mutationGeneration=" + failure.mutationGeneration()
                        );
                    } catch (RuntimeException | LinkageError throwable) {
                        long count = HOOK_FAILURES.record();
                        if (HOOK_FAILURES.shouldLog(count)) {
                            MCVulkanRT.LOGGER.warn(
                                    "async RT snapshot retry enqueue failed: section=({}, {}, {}), failures={}",
                                    key.x(), key.y(), key.z(), count, throwable
                            );
                        }
                    }
                }
            }
        }
        mutateScene(ingress -> ingress.onForegroundSectionSnapshotReplacements(
                snapshots,
                Set.copyOf(publishedKeys)
        ));
        for (SectionVoxelSnapshot snapshot : completed.values()) {
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_SCENE_PUBLISHED,
                    SectionLifecycleFlightRecorder.SOURCE_FOREGROUND_COMPILED,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    snapshot, -1L, -1L, -1L, SceneUpdateBatch.SOURCE_CHUNK_STREAMING,
                    completed.size(), 0L
            );
        }
    }

    private static Map<SectionKey, SectionVoxelSnapshot> mergeCompletedSnapshots(
            Map<SectionKey, SectionVoxelSnapshot> primary,
            Map<SectionKey, SectionVoxelSnapshot> authoritative
    ) {
        if (primary.isEmpty()) {
            return authoritative;
        }
        if (authoritative.isEmpty()) {
            return primary;
        }
        LinkedHashMap<SectionKey, SectionVoxelSnapshot> merged = new LinkedHashMap<>(primary);
        merged.putAll(authoritative);
        return Map.copyOf(merged);
    }

    private static Map<SectionKey, Integer> mergeSourceFlags(
            Map<SectionKey, Integer> primary,
            Map<SectionKey, Integer> authoritative
    ) {
        if (primary.isEmpty()) {
            return authoritative;
        }
        if (authoritative.isEmpty()) {
            return primary;
        }
        LinkedHashMap<SectionKey, Integer> merged = new LinkedHashMap<>(primary);
        authoritative.forEach((key, flags) -> merged.merge(key, flags, (left, right) -> left | right));
        return Map.copyOf(merged);
    }

    private static Map<SectionKey, Long> mergeMutationGenerations(
            Map<SectionKey, Long> primary,
            Map<SectionKey, Long> authoritative
    ) {
        if (primary.isEmpty()) {
            return authoritative;
        }
        if (authoritative.isEmpty()) {
            return primary;
        }
        LinkedHashMap<SectionKey, Long> merged = new LinkedHashMap<>(primary);
        authoritative.forEach((key, generation) -> merged.merge(key, generation, Math::max));
        return Map.copyOf(merged);
    }

    private static synchronized PackedSectionMembership immutableSourceDrainTarget(
            PackedSectionMembership extractionTarget
    ) {
        Objects.requireNonNull(extractionTarget, "extractionTarget");
        Set<SectionKey> pendingRefreshKeys = PENDING_SECTION_REFRESHES.snapshotKeys();
        if (immutableSourceDrainExtractionIdentity == extractionTarget
                && immutableSourceDrainPendingIdentity == pendingRefreshKeys) {
            return immutableSourceDrainPublication;
        }
        if (pendingRefreshKeys.isEmpty()) {
            immutableSourceDrainExtractionIdentity = extractionTarget;
            immutableSourceDrainPendingIdentity = pendingRefreshKeys;
            immutableSourceDrainPublication = extractionTarget;
            return immutableSourceDrainPublication;
        }
        PackedSectionMembership.Builder builder = IMMUTABLE_SOURCE_DRAIN_TARGET_BUILDER.reset(
                extractionTarget.size() + pendingRefreshKeys.size()
        );
        for (SectionKey key : extractionTarget) {
            builder.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
        }
        for (SectionKey key : pendingRefreshKeys) {
            builder.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
        }
        immutableSourceDrainPublication = builder.buildCanonical(immutableSourceDrainPublication);
        immutableSourceDrainExtractionIdentity = extractionTarget;
        immutableSourceDrainPendingIdentity = pendingRefreshKeys;
        return immutableSourceDrainPublication;
    }

    private static synchronized void resetImmutableSourceDrainPublication() {
        immutableSourceDrainExtractionIdentity = PackedSectionMembership.empty();
        immutableSourceDrainPendingIdentity = Set.of();
        immutableSourceDrainPublication = PackedSectionMembership.empty();
        IMMUTABLE_SOURCE_DRAIN_TARGET_BUILDER.reset(16);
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
                                PENDING_CHUNK_REPLACEMENTS.snapshotKeys(),
                                PENDING_RESIDENT_CHUNK_REPLACEMENTS.snapshotKeys()
                        ),
                        PENDING_SECTION_REFRESHES.snapshotKeys()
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
        var frameFacts = RendererApiFrameAdapter.adapt(
                frameState,
                FRAME_ENVIRONMENT.latestLightmap(),
                FRAME_ENVIRONMENT.latestFog(),
                textureSampling
        );
        if (frameFacts != null) {
            RendererClientLifecycle.observeFrame(frameFacts);
        }
    }

    public static String visibleSections(Iterable<SectionRenderDispatcher.RenderSection> visibleSections) {
        if (visibleSections == null) {
            return lastVisibleSectionClassification;
        }
        long stageStartNanos = System.nanoTime();
        /*
         * LevelExtractor republishes Minecraft's frustum list every frame.  On
         * a stationary view that list normally contains the exact same section
         * nodes and compiled-mesh states, yet the old bridge eagerly allocated
         * SectionKey/List/Set/ExtractionTarget objects before discovering this.
         *
         * Keep the previous raw MC profile with the immutable publication and
         * compare every node and drawable bit first.  This is deliberately an
         * exact sequence comparison rather than a hash: visibility order is
         * part of the per-view contract and a collision must never suppress a
         * real Minecraft frustum update.  The vanilla source is a reusable
         * ObjectArrayList; for an unfamiliar one-shot Iterable, retain the
         * conservative allocation path rather than assuming it can be replayed.
        */
        boolean bootstrapPending = renderReplacementBootstrapPending();
        /*
         * Before takeover, a live-geometry change can alter the bounded first
         * front even when Minecraft republishes the same section-node profile.
         * After takeover, RendererSceneAuthority consumes terrain residency as
         * its own coherent publication and replays the last raster observation.
         * Including that revision here would make the bridge rebuild the same
         * 32-view resident set a second time for every residency delta.
         */
        long residentRayCoverageRevision = bootstrapPending
                ? TERRAIN_RESIDENCY.snapshot().revision()
                : Long.MIN_VALUE;
        if (visibleSections instanceof List<?> sectionList
                && lastVisibleSectionPublication.matches(
                        sectionList, residentRayCoverageRevision, bootstrapPending
                )) {
            VISIBLE_SECTIONS_TIMING.collectMicros += elapsedMicros(stageStartNanos);
            VISIBLE_SECTIONS_TIMING.exactDuplicates++;
            VISIBLE_SECTIONS_TIMING.calls++;
            VISIBLE_SECTIONS_TIMING.maybeLog();
            return lastVisibleSectionClassification;
        }
        TerrainResidencySnapshot terrainResidency = TERRAIN_RESIDENCY.snapshot();
        PackedSectionMembership residentGeometry = packedResidentGeometry(terrainResidency);
        int expectedSections = visibleSections instanceof List<?> sectionList ? sectionList.size() : 16;
        PackedSectionMembership.Builder rayGeometry = VISIBLE_RAY_GEOMETRY_BUILDER.reset(expectedSections);
        LongOpenHashSet drawableMembership = VISIBLE_DRAWABLE_MEMBERSHIP;
        drawableMembership.clear();
        int diagnosticUncompiledCount = 0;
        int diagnosticDrawableCount = 0;
        int uncompiledCount = 0;
        int emptyCount = 0;
        int drawableCount = 0;
        long[] sectionNodes = new long[expectedSections];
        boolean[] drawableByNode = new boolean[sectionNodes.length];
        int sectionCount = 0;
        for (SectionRenderDispatcher.RenderSection section : visibleSections) {
            if (section == null) {
                continue;
            }
            long node = section.getSectionNode();
            if (sectionCount == sectionNodes.length) {
                int nextCapacity = Math.max(16, sectionNodes.length * 2);
                sectionNodes = Arrays.copyOf(sectionNodes, nextCapacity);
                drawableByNode = Arrays.copyOf(drawableByNode, nextCapacity);
            }
            if (residentGeometry.containsPacked(node)) {
                rayGeometry.addPacked(node);
            }
            SectionMesh mesh = section.getSectionMesh();
            boolean drawable = mesh != CompiledSectionMesh.UNCOMPILED
                    && mesh != CompiledSectionMesh.EMPTY
                    && mesh.hasRenderableLayers();
            if (mesh == CompiledSectionMesh.UNCOMPILED) {
                uncompiledCount++;
                if (diagnosticUncompiledCount < VISIBLE_SECTION_DIAGNOSTIC_KEY_LIMIT) {
                    VISIBLE_UNCOMPILED_DIAGNOSTIC_NODES[diagnosticUncompiledCount++] = node;
                }
            } else if (drawable) {
                drawableCount++;
                drawableMembership.add(node);
                if (diagnosticDrawableCount < VISIBLE_SECTION_DIAGNOSTIC_KEY_LIMIT) {
                    VISIBLE_DRAWABLE_DIAGNOSTIC_NODES[diagnosticDrawableCount++] = node;
                }
            } else {
                emptyCount++;
            }
            sectionNodes[sectionCount] = node;
            drawableByNode[sectionCount] = drawable;
            sectionCount++;
        }
        lastVisibleSectionClassification = visibleSectionClassification(
                sectionCount,
                uncompiledCount,
                emptyCount,
                drawableCount,
                VISIBLE_UNCOMPILED_DIAGNOSTIC_NODES,
                diagnosticUncompiledCount,
                VISIBLE_DRAWABLE_DIAGNOSTIC_NODES,
                diagnosticDrawableCount
        );
        VISIBLE_SECTIONS_TIMING.collectMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        /*
         * The immutable-source ticket must be exactly the compiler-owned
         * frustum.  Resident cache coverage is a lifetime policy for sources
         * that have already reached the RT scene; admitting it here turns a
         * 32-chunk cache window into thousands of first-front compiler jobs.
         *
         * The renderer adds resident source sections back to its persistent
         * coverage after replacement has committed.  Keeping those two phases
         * separate is the same bounded-front / persistent-residency split used
         * by an RDG-style scene update: a cache membership change cannot expand
         * the synchronous first-present dependency graph.
         */
        /*
         * This publication is Minecraft's raster/foreground fact. Persistent
         * resident geometry is combined exactly once by RendererSceneAuthority;
         * duplicating it here made bridge and renderer own competing full-scene
         * snapshots and turned each residency delta into O(view-distance) work.
         */
        ExtractionTarget previousVisibleTarget = VISIBLE_SECTION_TARGET.get();
        PackedSectionMembership nextVisibleKeys = rayGeometry.buildCanonical(
                previousVisibleTarget.membership()
        );
        List<SectionKey> immutableKeys = nextVisibleKeys.orderedKeys();
        VisibleSectionPublication publication = new VisibleSectionPublication(
                sectionNodes,
                drawableByNode,
                sectionCount,
                residentRayCoverageRevision,
                bootstrapPending
        );
        if (publication.hasSameProfile(lastVisibleSectionPublication)) {
            VISIBLE_SECTIONS_TIMING.exactDuplicates++;
            VISIBLE_SECTIONS_TIMING.calls++;
            VISIBLE_SECTIONS_TIMING.maybeLog();
            return lastVisibleSectionClassification;
        } else {
            VISIBLE_SECTIONS_TIMING.changedPublications++;
            lastVisibleSectionPublication = publication;
        }
        VISIBLE_SECTIONS_TIMING.freezeMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        RtForegroundAdmissionFlightRecorder.observeVisibleAuthority(nextVisibleKeys);
        RtFirstFrontCausalityRecorder.recordVisibleAuthority(
                sectionCount,
                nextVisibleKeys,
                drawableCount,
                key -> drawableMembership.contains((long) SectionPos.asLong(key.x(), key.y(), key.z()))
        );
        VISIBLE_SECTIONS_TIMING.flightRecorderMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        ExtractionTarget nextVisibleTarget = previousVisibleTarget.keys().equals(nextVisibleKeys)
                ? previousVisibleTarget
                : ExtractionTarget.fromMembership(nextVisibleKeys, previousVisibleTarget);
        Set<SectionKey> previousVisibleSectionKeys = VISIBLE_SECTION_TARGET
                .getAndSet(nextVisibleTarget)
                .keys();
        refreshEffectiveExtractionTarget();
        VISIBLE_SECTIONS_TIMING.targetIndexMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        for (SectionKey key : nextVisibleKeys) {
            if (!previousVisibleSectionKeys.contains(key)) {
                RtSceneCausalityRecorder.recordSection(
                        RtSceneCausalityRecorder.HOST_VISIBLE,
                        key,
                        -1L,
                        -1L,
                        drawableMembership.contains(
                                (long) SectionPos.asLong(key.x(), key.y(), key.z())
                        ) ? 1L : 0L,
                        0
                );
            }
        }
        for (SectionKey key : previousVisibleSectionKeys) {
            if (!nextVisibleKeys.contains(key)) {
                RtSceneCausalityRecorder.recordSection(
                        RtSceneCausalityRecorder.MC_HIDDEN,
                        key,
                        -1L,
                        -1L,
                        0L,
                        0
                );
            }
        }
        VISIBLE_SECTIONS_TIMING.causalityDiffMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        Set<ChunkKey> nextVisibleChunkKeys = nextVisibleKeys.chunkColumns();
        VISIBLE_CHUNK_KEYS.set(nextVisibleChunkKeys);
        VISIBLE_SECTIONS_TIMING.chunkColumnsMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        mutateScene(ingress -> ingress.onVisibleSectionKeys(nextVisibleKeys));
        invokeFrame(
                "visibleSections",
                renderer -> renderer.onObservedVisibleSections(nextVisibleKeys, nextVisibleKeys)
        );
        VISIBLE_SECTIONS_TIMING.publishMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        refreshRtSourcePreparationExtractionTarget();
        VISIBLE_SECTIONS_TIMING.refreshTargetMicros += elapsedMicros(stageStartNanos);
        VISIBLE_SECTIONS_TIMING.calls++;
        VISIBLE_SECTIONS_TIMING.maybeLog();
        /*
         * LevelExtractor has just published Minecraft's authoritative frustum.
         * Queue and extract its newly visible chunk sources before pumping RT so
         * the priority view installed above can select these sections in this
         * same loading-covered frame. The old order pumped first and left the
         * new foreground waiting for a later outer frame, which is exactly the
         * post-loading 38 -> 49 -> 55 expansion observed by the flight recorder.
         */
        return lastVisibleSectionClassification;
    }

    private static long elapsedMicros(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000L;
    }

    private static final class VisibleSectionsTiming {
        private long calls;
        private long collectMicros;
        private long freezeMicros;
        private long flightRecorderMicros;
        private long targetIndexMicros;
        private long causalityDiffMicros;
        private long chunkColumnsMicros;
        private long publishMicros;
        private long refreshTargetMicros;
        private long exactDuplicates;
        private long changedPublications;
        private long windowStartNanos;
        private final long[] last = new long[11];

        private void maybeLog() {
            if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
                return;
            }
            long now = System.nanoTime();
            if (windowStartNanos == 0L) {
                windowStartNanos = now;
                remember();
                return;
            }
            if (now - windowStartNanos < 1_000_000_000L) {
                return;
            }
            RtTakeoverTimeline.logSmokeAggregate(
                    "visibleSectionsStages",
                    "windowMs=" + (now - windowStartNanos) / 1_000_000L
                            + ", calls=" + delta(calls, last[0])
                            + ", exactDuplicates=" + delta(exactDuplicates, last[9])
                            + ", changedPublications=" + delta(changedPublications, last[10])
                            + ", micros={collect=" + delta(collectMicros, last[1])
                            + ", freeze=" + delta(freezeMicros, last[2])
                            + ", flightRecorder=" + delta(flightRecorderMicros, last[3])
                            + ", targetIndex=" + delta(targetIndexMicros, last[4])
                            + ", causalityDiff=" + delta(causalityDiffMicros, last[5])
                            + ", chunkColumns=" + delta(chunkColumnsMicros, last[6])
                            + ", publish=" + delta(publishMicros, last[7])
                            + ", refreshTarget=" + delta(refreshTargetMicros, last[8]) + "}"
            );
            windowStartNanos = now;
            remember();
        }

        private void remember() {
            last[0] = calls;
            last[1] = collectMicros;
            last[2] = freezeMicros;
            last[3] = flightRecorderMicros;
            last[4] = targetIndexMicros;
            last[5] = causalityDiffMicros;
            last[6] = chunkColumnsMicros;
            last[7] = publishMicros;
            last[8] = refreshTargetMicros;
            last[9] = exactDuplicates;
            last[10] = changedPublications;
        }

        private static long delta(long current, long previous) {
            return Math.max(0L, current - previous);
        }
    }

    static boolean sameVisibleSectionProfile(
            long[] previousNodes,
            boolean[] previousDrawable,
            long[] currentNodes,
            boolean[] currentDrawable
    ) {
        Objects.requireNonNull(previousNodes, "previousNodes");
        Objects.requireNonNull(previousDrawable, "previousDrawable");
        Objects.requireNonNull(currentNodes, "currentNodes");
        Objects.requireNonNull(currentDrawable, "currentDrawable");
        if (previousNodes.length != previousDrawable.length
                || currentNodes.length != currentDrawable.length) {
            throw new IllegalArgumentException("section profile node and drawable counts must match");
        }
        if (previousNodes.length != currentNodes.length) {
            return false;
        }
        for (int index = 0; index < previousNodes.length; index++) {
            if (previousNodes[index] != currentNodes[index]
                    || previousDrawable[index] != currentDrawable[index]) {
                return false;
            }
        }
        return true;
    }

    static boolean sameVisibleAuthorityEpoch(
            long previousResidentRevision,
            boolean previousBootstrapPending,
            long currentResidentRevision,
            boolean currentBootstrapPending
    ) {
        return previousResidentRevision == currentResidentRevision
                && previousBootstrapPending == currentBootstrapPending;
    }

    private record VisibleSectionPublication(
            long[] sectionNodes,
            boolean[] drawableByNode,
            int sectionCount,
            long residentRayCoverageRevision,
            boolean bootstrapPending
    ) {
        private VisibleSectionPublication {
            if (sectionCount < 0 || sectionCount > sectionNodes.length || sectionCount > drawableByNode.length) {
                throw new IllegalArgumentException("section publication profile count is out of bounds");
            }
            sectionNodes = Arrays.copyOf(sectionNodes, sectionCount);
            drawableByNode = Arrays.copyOf(drawableByNode, sectionCount);
        }

        private static VisibleSectionPublication empty() {
            return new VisibleSectionPublication(
                    new long[0], new boolean[0], 0, Long.MIN_VALUE, true
            );
        }

        private boolean matches(
                List<?> sections,
                long currentResidentRayCoverageRevision,
                boolean currentBootstrapPending
        ) {
            if (!sameVisibleAuthorityEpoch(
                    residentRayCoverageRevision,
                    bootstrapPending,
                    currentResidentRayCoverageRevision,
                    currentBootstrapPending
            )) {
                return false;
            }
            if (sections.size() != sectionCount) {
                return false;
            }
            for (int index = 0; index < sectionCount; index++) {
                Object candidate = sections.get(index);
                if (!(candidate instanceof SectionRenderDispatcher.RenderSection section)) {
                    return false;
                }
                if (section.getSectionNode() != sectionNodes[index]) {
                    return false;
                }
                SectionMesh mesh = section.getSectionMesh();
                boolean drawable = mesh != CompiledSectionMesh.UNCOMPILED
                        && mesh != CompiledSectionMesh.EMPTY
                        && mesh.hasRenderableLayers();
                if (drawable != drawableByNode[index]) {
                    return false;
                }
            }
            return true;
        }

        private boolean hasSameProfile(VisibleSectionPublication other) {
            Objects.requireNonNull(other, "other");
            if (!sameVisibleAuthorityEpoch(
                    residentRayCoverageRevision,
                    bootstrapPending,
                    other.residentRayCoverageRevision,
                    other.bootstrapPending
            )
                    || sectionCount != other.sectionCount) {
                return false;
            }
            for (int index = 0; index < sectionCount; index++) {
                if (sectionNodes[index] != other.sectionNodes[index]
                        || drawableByNode[index] != other.drawableByNode[index]) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * Owns stable renderer keys for Minecraft section nodes without retaining
     * mutable vanilla render-section objects.
     *
     * <p>A frustum delta normally changes only a small number of nodes. Reusing
     * their value identities makes allocation proportional to that delta rather
     * than to the complete 32-chunk view. Access-order eviction keeps the active
     * view resident while remaining render-thread owned, bounded, and cleared on
     * world replacement. Published immutable sets continue to own any evicted
     * keys they still use.</p>
     */
    static final class VisibleSectionKeyCache {
        private final int capacity;
        private final Long2ObjectLinkedOpenHashMap<SectionKey> keys = new Long2ObjectLinkedOpenHashMap<>();

        VisibleSectionKeyCache(int capacity) {
            if (capacity <= 0) {
                throw new IllegalArgumentException("capacity must be positive");
            }
            this.capacity = capacity;
        }

        SectionKey key(long sectionNode) {
            SectionKey existing = keys.getAndMoveToLast(sectionNode);
            if (existing != null) {
                return existing;
            }
            SectionKey created = new SectionKey(
                    SectionPos.x(sectionNode),
                    SectionPos.y(sectionNode),
                    SectionPos.z(sectionNode)
            );
            keys.putAndMoveToLast(sectionNode, created);
            if (keys.size() > capacity) {
                keys.removeFirst();
            }
            return created;
        }

        int size() {
            return keys.size();
        }

        void clear() {
            keys.clear();
        }
    }

    private static PackedSectionMembership packedResidentGeometry(
            TerrainResidencySnapshot terrainResidency
    ) {
        Objects.requireNonNull(terrainResidency, "terrainResidency");
        return terrainResidency.geometryMembership();
    }

    private static Set<SectionKey> foregroundRayGeometrySectionKeys(Set<SectionKey> rasterVisibleKeys) {
        Objects.requireNonNull(rasterVisibleKeys, "rasterVisibleKeys");
        return foregroundRayGeometrySectionKeys(
                rasterVisibleKeys,
                TERRAIN_RESIDENCY.snapshot().geometrySections()
        );
    }

    /** Intersects two renderer-owned immutable facts without manufacturing section identities. */
    static Set<SectionKey> foregroundRayGeometrySectionKeys(
            Set<SectionKey> rasterVisibleKeys,
            Set<SectionKey> residentGeometrySectionKeys
    ) {
        Objects.requireNonNull(rasterVisibleKeys, "rasterVisibleKeys");
        Objects.requireNonNull(residentGeometrySectionKeys, "residentGeometrySectionKeys");
        if (rasterVisibleKeys.isEmpty() || residentGeometrySectionKeys.isEmpty()) {
            return Set.of();
        }
        if (rasterVisibleKeys instanceof PackedSectionMembership packedMembership) {
            return packedMembership.intersect(residentGeometrySectionKeys);
        }
        LinkedHashSet<SectionKey> coverage = new LinkedHashSet<>();
        for (SectionKey key : rasterVisibleKeys) {
            if (residentGeometrySectionKeys.contains(key)) {
                coverage.add(key);
            }
        }
        if (coverage.size() == rasterVisibleKeys.size()) {
            return Set.copyOf(rasterVisibleKeys);
        }
        return Collections.unmodifiableSet(coverage);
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

    private static void recordResidentRayGeometry(ChunkKey chunkKey, LevelChunk chunk) {
        TERRAIN_RESIDENCY.replaceChunkGeometry(chunkKey, rayGeometrySectionKeys(chunkKey, chunk));
    }

    private static void refreshResidentRayGeometrySection(ClientLevel level, SectionKey key) {
        if (level == null || key == null) {
            return;
        }
        LevelChunk chunk = level.getChunkSource().getChunk(key.x(), key.z(), ChunkStatus.FULL, false);
        if (chunk == null) {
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
        Set<SectionKey> extractionTicket = IMMUTABLE_SOURCE_ADMISSION_TARGET.get();
        if (shouldExtractCompiledSectionSnapshot(key, extractionTicket)
                && !ASYNC_FALLBACK_SNAPSHOT_PIPELINE.hasCurrentSource(key)) {
            long snapshotStartNanos = System.nanoTime();
            try {
                SectionVoxelSnapshot snapshot = CHUNK_SECTION_EXTRACTOR.extractCompiledSection(region, sectionPos);
                if (SectionRenderTraceRecorder.enabled()) {
                    /*
                     * MeshData is transient and the original CompileTask closes it
                     * immediately after this hook. Bind its decoded quads to the
                     * exact immutable snapshot that will later drive the RT worker.
                     */
                    SectionRenderTraceRecorder.attachVanilla(
                            snapshot,
                            liveTrace != null
                                    ? liveTrace
                                    : VanillaCompiledSectionTraceCapture.capture(key, results.renderedLayers)
                    );
                }
                SectionLifecycleFlightRecorder.record(
                        SectionLifecycleFlightRecorder.STAGE_SOURCE_CAPTURED,
                        SectionLifecycleFlightRecorder.SOURCE_HOST_COMPILE,
                        SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                        snapshot, -1L, -1L, -1L, 0,
                        COMPILED_SECTION_SNAPSHOT_INBOX.pendingSnapshots(), snapshot.primitivePayloadBytes()
                );
                Set<SectionKey> completionTicket = IMMUTABLE_SOURCE_ADMISSION_TARGET.get();
                boolean ticketChanged = completionTicket != extractionTicket;
                boolean published = COMPILED_SECTION_SNAPSHOT_INBOX.publish(
                        snapshot,
                        shouldExtractCompiledSectionSnapshot(key, completionTicket)
                );
                if (published) {
                    TERRAIN_DIAGNOSTICS.recordActiveFallbackCompiledSourceArrival(key);
                }
                SectionLifecycleFlightRecorder.record(
                        published
                                ? SectionLifecycleFlightRecorder.STAGE_SOURCE_PUBLISHED
                                : SectionLifecycleFlightRecorder.STAGE_SOURCE_REJECTED,
                        SectionLifecycleFlightRecorder.SOURCE_HOST_COMPILE,
                        published
                                ? SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED
                                : SectionLifecycleFlightRecorder.OUTCOME_STALE,
                        snapshot, -1L, -1L, -1L, 0,
                        COMPILED_SECTION_SNAPSHOT_INBOX.pendingSnapshots(), ticketChanged ? 1L : 0L
                );
                if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                    RtSectionGeometryParityRecorder.recordWorkerSnapshot(snapshot);
                    TERRAIN_DIAGNOSTICS.recordCompiledSnapshot(
                            ticketChanged,
                            published,
                            System.nanoTime() - snapshotStartNanos,
                            snapshot.primitivePayloadBytes()
                    );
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
        } else if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            TERRAIN_DIAGNOSTICS.recordCompiledPreflightRejected();
            classifyCompiledSnapshotPreflightRejection(key, extractionTicket);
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
        if (region == null) {
            return ImmutableSourceAdmission.RETRY_REQUIRED;
        }
        SectionKey key = new SectionKey(SectionPos.x(sectionNode), SectionPos.y(sectionNode), SectionPos.z(sectionNode));
        int pendingSourceFlags = PENDING_SECTION_REFRESHES.sourceFlagsFor(key);
        long mutationGeneration = PENDING_SECTION_REFRESHES.mutationGenerationFor(key);
        boolean mutationTicketPresent = mutationGeneration > 0L;
        Set<SectionKey> extractionTarget = extractionTargetSectionKeys();
        if (!immutableSourceRequiredForCurrentTarget(
                mutationTicketPresent,
                shouldExtractCompiledSectionSnapshot(key, extractionTarget)
        )) {
            return ImmutableSourceAdmission.NOT_REQUIRED;
        }
        boolean authoritativeRefreshTicketPresent = playerChanged || pendingSourceFlags != 0;
        if (playerChanged && !mutationTicketPresent) {
            /*
             * Player dirtiness without its producer generation cannot safely
             * supersede an older source. Preserve Minecraft's dirty bit and let
             * the block-mutation hook publish the missing generation first.
             */
            return ImmutableSourceAdmission.RETRY_REQUIRED;
        }
        if (!immutableSourceTicketPermitsAdmission(
                authoritativeRefreshTicketPresent,
                IMMUTABLE_SOURCE_ADMISSION_TARGET.get().contains(key)
        )) {
            return ImmutableSourceAdmission.RETRY_REQUIRED;
        }
        /*
         * A current source owns an immutable RenderSectionRegion through worker completion and
         * target drain. Re-admitting the same streaming region only supersedes that generation,
         * causing a second dense capture with no newer world fact. A mutation ticket is the one
         * explicit exception: it represents new content and must replace the prior source.
         */
        if (shouldReuseCurrentImmutableSource(
                authoritativeRefreshTicketPresent,
                ASYNC_FALLBACK_SNAPSHOT_PIPELINE.hasCurrentSource(key)
        )) {
            return ImmutableSourceAdmission.ACCEPTED;
        }
        int sourceFlags = authoritativeRefreshTicketPresent
                ? pendingSourceFlags | (playerChanged ? SceneUpdateBatch.sourceFlagsForBlockMutation() : 0)
                : SceneUpdateBatch.sourceFlagsForChunkStreaming();
        AsyncRtSectionSnapshotPipeline.SourceAdmission admission =
                ASYNC_FALLBACK_SNAPSHOT_PIPELINE.submitExistingRegion(
                        key,
                        region,
                        sourceFlags,
                        mutationTicketPresent ? mutationGeneration : 0L
                );
        if (admission.accepted() && authoritativeRefreshTicketPresent) {
            /*
             * The accepted RenderSectionRegion is the immutable payload for
             * this mutation ticket. Consume it now; waiting until worker drain
             * would run after latestVersion is cleared and requeue the same
             * edit forever. A later block edit creates a fresh ticket.
             */
            if (mutationTicketPresent) {
                PENDING_SECTION_REFRESHES.removeMutationCoveredBy(
                        key,
                        admission.mutationGeneration()
                );
            } else {
                PENDING_SECTION_REFRESHES.remove(key);
            }
        }
        SectionLifecycleFlightRecorder.record(
                admission.accepted()
                        ? SectionLifecycleFlightRecorder.STAGE_SOURCE_ADMITTED
                        : SectionLifecycleFlightRecorder.STAGE_SOURCE_REJECTED,
                SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                admission.outcome().jfrOutcome(),
                key,
                sourceFlags,
                admission.version(),
                mutationTicketPresent ? mutationGeneration : -1L,
                -1L,
                0,
                admission.queueDepth(),
                admission.outcome().ordinal()
        );
        return admission.retryRequired()
                ? ImmutableSourceAdmission.RETRY_REQUIRED
                : ImmutableSourceAdmission.ACCEPTED;
    }

    static boolean immutableSourceTicketPermitsAdmission(
            boolean mutationTicketPresent,
            boolean bootstrapTicketPresent
    ) {
        /*
         * A player mutation updates an already-resident section and therefore
         * must not depend on the missing-source bootstrap ticket set.
         */
        return mutationTicketPresent || bootstrapTicketPresent;
    }

    static boolean shouldReuseCurrentImmutableSource(
            boolean mutationTicketPresent,
            boolean currentSourcePresent
    ) {
        return !mutationTicketPresent && currentSourcePresent;
    }

    static boolean immutableSourceRequiredForCurrentTarget(
            boolean mutationTicketPresent,
            boolean targetContainsSection
    ) {
        return mutationTicketPresent || targetContainsSection;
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
        long frameSequence = frameState != null && frameState.valid()
                ? frameState.sequence()
                : Long.MIN_VALUE;
        long observed = lastImmutableSourceRequestFrame.get();
        if (observed == frameSequence
                || !lastImmutableSourceRequestFrame.compareAndSet(observed, frameSequence)) {
            return;
        }
        ExtractionTarget extractionTarget = extractionTarget();
        PackedSectionMembership target = extractionTarget.membership();
        Set<SectionKey> pendingRefreshKeys = PENDING_SECTION_REFRESHES.snapshotKeys();
        Map<SectionKey, Long> pendingMutationGenerations =
                PENDING_SECTION_REFRESHES.snapshotMutationGenerations();
        PackedSectionMembership admissionMembership = immutableSourceDrainTarget(target);
        ASYNC_FALLBACK_SNAPSHOT_PIPELINE.reconcileTarget(admissionMembership);
        if (admissionMembership.isEmpty()) {
            IMMUTABLE_SOURCE_ADMISSION_TARGET.set(Set.of());
            return;
        }
        RendererUpdateLoop.BacklogSnapshot backlog = rendererBacklogSnapshot();
        int interactiveAdmissionSlots = Math.min(
                MAX_VISIBLE_SOURCE_DIRTY_REQUESTS_PER_FRAME,
                ASYNC_FALLBACK_SNAPSHOT_PIPELINE.availableInteractiveAdmissionSlots()
        );
        int foregroundAdmissionSlots = Math.min(
                MAX_VISIBLE_SOURCE_DIRTY_REQUESTS_PER_FRAME,
                ASYNC_FALLBACK_SNAPSHOT_PIPELINE.availableForegroundAdmissionSlots()
        );
        if (interactiveAdmissionSlots <= 0 && foregroundAdmissionSlots <= 0) {
            IMMUTABLE_SOURCE_ADMISSION_TARGET.set(Set.of());
            return;
        }
        /*
         * CPU backpressure is a throughput signal, not an ownership revocation.
         * Returning an empty target here made reconcileTarget cancel every
         * non-mutation source, so a sustained section-build backlog could stop
         * source production indefinitely. Keep the admission bounded to one
         * section under pressure; this preserves forward progress for the
         * camera-local source lane without reopening a full extraction burst.
         */
        if (backlog.isCpuBackpressured()) {
            interactiveAdmissionSlots = Math.min(interactiveAdmissionSlots, 1);
        }
        if (backlog.isCpuBackpressured()) {
            foregroundAdmissionSlots = Math.min(foregroundAdmissionSlots, 1);
        }
        Comparator<SectionKey> priority = immutableSourcePriority(frameState);
        List<SectionKey> mutationCandidates = selectHighestPrioritySections(
                pendingMutationGenerations.keySet(),
                priority,
                interactiveAdmissionSlots,
                key -> !ASYNC_FALLBACK_SNAPSHOT_PIPELINE.currentSourceCoversMutation(
                        key,
                        pendingMutationGenerations.getOrDefault(key, 0L)
                )
        );
        LinkedHashSet<SectionKey> admitted = new LinkedHashSet<>(mutationCandidates);
        /*
         * Source recovery is a lifecycle lane, not spare capacity left over by packet/light
         * refreshes. The previous serial budget selected refresh tickets first, so a sustained
         * streaming backlog could permanently starve the one missing source that blocked an
         * immutable successor generation. Interactive mutations retain their independent quota;
         * the foreground quota is shared fairly between recovery and ordinary refresh work.
         */
        Set<SectionKey> missingSources = missingReusableForegroundSections(admissionMembership);
        boolean ordinaryRefreshPending = hasOrdinaryRefreshCandidate(
                pendingRefreshKeys,
                pendingMutationGenerations
        );
        int sourceRecoverySlots = sourceRecoverySlots(
                foregroundAdmissionSlots,
                !missingSources.isEmpty(),
                ordinaryRefreshPending,
                backlog.hasLargeSceneBacklog()
        );
        List<SectionKey> sourceMissingCandidates = selectHighestPrioritySections(
                missingSources,
                priority,
                sourceRecoverySlots,
                key -> !ASYNC_FALLBACK_SNAPSHOT_PIPELINE.hasCurrentSource(key)
                        && !COMPILED_SECTION_SNAPSHOT_INBOX.hasPendingSnapshot(key)
                        && !admitted.contains(key)
        );
        recordSourceRecoveryDecision(
                frameSequence,
                missingSources,
                sourceMissingCandidates,
                mutationCandidates,
                sourceRecoverySlots,
                backlog
        );
        admitted.addAll(sourceMissingCandidates);
        int remainingForegroundSlots = Math.max(0, foregroundAdmissionSlots - sourceMissingCandidates.size());
        int ordinaryRefreshSlots = backlog.hasLargeSceneBacklog()
                ? Math.min(remainingForegroundSlots, 1)
                : remainingForegroundSlots;
        /*
         * Full chunk packets replace LevelChunkSection storage in place. Minecraft 26.2 updates
         * its empty-section index but does not mark every still-nonempty section dirty, so an
         * already-resident RT source is not evidence that it represents the packet generation.
         * Explicit refresh tickets retain the other half of the foreground lane and supersede any
         * older in-flight immutable source for the same stable section slot.
         */
        List<SectionKey> refreshCandidates = selectHighestPrioritySections(
                pendingRefreshKeys,
                priority,
                ordinaryRefreshSlots,
                key -> !pendingMutationGenerations.containsKey(key)
                        && !admitted.contains(key)
        );
        admitted.addAll(refreshCandidates);
        for (SectionKey key : admitted) {
            tracker.setDirty(key.x(), key.y(), key.z(), false);
        }
        Set<SectionKey> publication = Set.copyOf(admitted);
        IMMUTABLE_SOURCE_ADMISSION_TARGET.set(publication);
        int requested = publication.size();
        if (requested != 0) {
            RtTakeoverTimeline.logEdgeOnce(
                    "rtImmutableSourceRequest:" + frameSequence + ':' + requested,
                    "rtImmutableSourceRequest",
                    "frame=" + frameSequence + ", requested=" + requested
                            + ", admissionTarget=" + admissionMembership.size()
            );
        }
    }

    private static void recordSourceRecoveryDecision(
            long frameSequence,
            Set<SectionKey> missingSources,
            List<SectionKey> selectedSources,
            List<SectionKey> mutationCandidates,
            int recoverySlots,
            RendererUpdateLoop.BacklogSnapshot backlog
    ) {
        if (missingSources.isEmpty()) {
            return;
        }
        long now = System.nanoTime();
        long next = nextSourceRecoveryDiagnosticNanos.get();
        if (now < next || !nextSourceRecoveryDiagnosticNanos.compareAndSet(next, now + 1_000_000_000L)) {
            return;
        }

        int currentWorker = 0;
        int compiledPending = 0;
        int mutationOwned = 0;
        int eligibleNotSelected = 0;
        SectionKey firstCurrentWorker = null;
        SectionKey firstCompiledPending = null;
        SectionKey firstEligible = null;
        for (SectionKey key : missingSources) {
            if (selectedSources.contains(key)) {
                continue;
            }
            if (ASYNC_FALLBACK_SNAPSHOT_PIPELINE.hasCurrentSource(key)) {
                currentWorker++;
                if (firstCurrentWorker == null) firstCurrentWorker = key;
            } else if (COMPILED_SECTION_SNAPSHOT_INBOX.hasPendingSnapshot(key)) {
                compiledPending++;
                if (firstCompiledPending == null) firstCompiledPending = key;
            } else if (mutationCandidates.contains(key)) {
                mutationOwned++;
            } else {
                eligibleNotSelected++;
                if (firstEligible == null) firstEligible = key;
            }
        }
        MCVulkanRT.LOGGER.warn(
                "rt source recovery decision: frame={}, missing={}, slots={}, selected={}, "
                        + "currentWorker={}, compiledPending={}, mutationOwned={}, eligibleNotSelected={}, "
                        + "firstCurrentWorker={}, firstCompiledPending={}, firstEligible={}, backlog={}",
                frameSequence,
                missingSources.size(),
                recoverySlots,
                selectedSources.size(),
                currentWorker,
                compiledPending,
                mutationOwned,
                eligibleNotSelected,
                firstCurrentWorker,
                firstCompiledPending,
                firstEligible,
                backlog
        );
        recordSourceRecoveryReason(firstCurrentWorker, 1, frameSequence, missingSources.size(), currentWorker);
        recordSourceRecoveryReason(firstCompiledPending, 2, frameSequence, missingSources.size(), compiledPending);
        recordSourceRecoveryReason(firstEligible, 4, frameSequence, missingSources.size(), eligibleNotSelected);
        if (!selectedSources.isEmpty()) {
            recordSourceRecoveryReason(
                    selectedSources.getFirst(), 5, frameSequence, missingSources.size(), selectedSources.size()
            );
        }
    }

    private static void recordSourceRecoveryReason(
            SectionKey key,
            int reason,
            long frameSequence,
            int missingSources,
            int reasonCount
    ) {
        if (key == null) {
            return;
        }
        SectionLifecycleFlightRecorder.record(
                SectionLifecycleFlightRecorder.STAGE_SOURCE_RECOVERY_DECISION,
                SectionLifecycleFlightRecorder.SOURCE_ASYNC_FALLBACK,
                reason == 5
                        ? SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED
                        : SectionLifecycleFlightRecorder.OUTCOME_RETRY_REQUIRED,
                key,
                reason,
                frameSequence,
                -1L,
                -1L,
                SceneUpdateBatch.SOURCE_CHUNK_STREAMING,
                reasonCount,
                missingSources
        );
    }

    /** Returns the bounded source-production ticket selected for this extraction frame. */
    public static Set<SectionKey> immutableSourceTargetSectionKeys() {
        return IMMUTABLE_SOURCE_ADMISSION_TARGET.get();
    }

    static Comparator<SectionKey> immutableSourcePriority(RendererFrameState frameState) {
        Comparator<SectionKey> stable = Comparator.comparingInt(SectionKey::x)
                .thenComparingInt(SectionKey::y)
                .thenComparingInt(SectionKey::z);
        if (frameState == null || !frameState.valid()) {
            return stable;
        }
        int cameraX = blockToSectionCoord(frameState.cameraX());
        int cameraY = blockToSectionCoord(frameState.cameraY());
        int cameraZ = blockToSectionCoord(frameState.cameraZ());
        return Comparator
                .comparingLong((SectionKey key) -> Math.max(
                        Math.abs((long) key.x() - cameraX),
                        Math.abs((long) key.z() - cameraZ)
                ))
                .thenComparingLong(key -> Math.abs((long) key.y() - cameraY))
                .thenComparing(stable);
    }

    /**
     * Retains only this frame's bounded admission budget while scanning the
     * coherent missing-source view. Sorting the whole 32-chunk target merely to
     * dirty sixteen sections turned source admission itself into a main-thread
     * loading stall.
     */
    static List<SectionKey> selectHighestPrioritySections(
            Iterable<SectionKey> keys,
            Comparator<SectionKey> priority,
            int limit,
            java.util.function.Predicate<SectionKey> eligible
    ) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(priority, "priority");
        Objects.requireNonNull(eligible, "eligible");
        if (limit <= 0) {
            return List.of();
        }
        PriorityQueue<SectionKey> selected = new PriorityQueue<>(limit, priority.reversed());
        for (SectionKey key : keys) {
            Objects.requireNonNull(key, "section key");
            if (!eligible.test(key)) {
                continue;
            }
            if (selected.size() < limit) {
                selected.add(key);
            } else if (priority.compare(key, selected.peek()) < 0) {
                selected.poll();
                selected.add(key);
            }
        }
        List<SectionKey> ordered = new ArrayList<>(selected);
        ordered.sort(priority);
        return List.copyOf(ordered);
    }

    static int fairSourceRecoverySlots(
            int foregroundAdmissionSlots,
            boolean sourceRecoveryPending,
            boolean ordinaryRefreshPending
    ) {
        if (foregroundAdmissionSlots < 0) {
            throw new IllegalArgumentException("foregroundAdmissionSlots must not be negative");
        }
        if (!sourceRecoveryPending || foregroundAdmissionSlots == 0) {
            return 0;
        }
        if (!ordinaryRefreshPending) {
            return foregroundAdmissionSlots;
        }
        /* Round up so a one-slot backpressure budget always advances lifecycle recovery. */
        return Math.max(1, (foregroundAdmissionSlots + 1) / 2);
    }

    /**
     * Keeps lifecycle recovery independent from ordinary streaming backpressure. A large renderer
     * backlog reserves at most one foreground admission for ordinary refresh and lends every other
     * available slot to exact-source recovery; genuine CPU saturation still clamps the shared
     * executor before this policy is evaluated.
     */
    static int sourceRecoverySlots(
            int foregroundAdmissionSlots,
            boolean sourceRecoveryPending,
            boolean ordinaryRefreshPending,
            boolean largeSceneBacklog
    ) {
        if (foregroundAdmissionSlots < 0) {
            throw new IllegalArgumentException("foregroundAdmissionSlots must not be negative");
        }
        if (!largeSceneBacklog) {
            return fairSourceRecoverySlots(
                    foregroundAdmissionSlots,
                    sourceRecoveryPending,
                    ordinaryRefreshPending
            );
        }
        if (!sourceRecoveryPending || foregroundAdmissionSlots == 0) {
            return 0;
        }
        if (!ordinaryRefreshPending) {
            return foregroundAdmissionSlots;
        }
        return Math.max(1, foregroundAdmissionSlots - 1);
    }

    private static boolean hasOrdinaryRefreshCandidate(
            Set<SectionKey> pendingRefreshKeys,
            Map<SectionKey, Long> pendingMutationGenerations
    ) {
        for (SectionKey key : pendingRefreshKeys) {
            if (!pendingMutationGenerations.containsKey(key)) {
                return true;
            }
        }
        return false;
    }

    public static void frustumVisibleSectionsPublished(
            Iterable<SectionRenderDispatcher.RenderSection> visibleSections
    ) {
        String classification = visibleSections(visibleSections);
        RtTakeoverTimeline.logEdge("frustumPublished", classification);
    }

    private static String visibleSectionClassification() {
        return lastVisibleSectionClassification;
    }

    private static String visibleSectionClassification(
            int visible,
            int uncompiled,
            int empty,
            int drawable,
            long[] uncompiledNodes,
            int uncompiledNodeCount,
            long[] drawableNodes,
            int drawableNodeCount
    ) {
        return "visible=" + visible
                + ", uncompiled=" + uncompiled
                + ", empty=" + empty
                + ", drawable=" + drawable
                + ", uncompiledKeys=" + diagnosticNodes(
                        uncompiledNodes, uncompiledNodeCount, uncompiled
                )
                + ", drawableKeys=" + diagnosticNodes(
                        drawableNodes, drawableNodeCount, drawable
                );
    }

    private static String emptyVisibleSectionClassification() {
        return "visible=0, uncompiled=0, empty=0, drawable=0, uncompiledKeys=[], drawableKeys=[]";
    }

    private static String diagnosticNodes(long[] nodes, int nodeCount, int totalCount) {
        if (totalCount <= 0 || nodeCount == 0) {
            return "[]";
        }
        /*
         * This method sits on the vanilla visibility publication path.  JFR
         * showed humongous String allocation rooted at Collection.toString()
         * here; diagnostics must describe the phase, not serialize a 32-view
         * distance worth of section objects.  Build a tiny deterministic sample
         * by hand so even a future caller that forgets to pre-sample cannot
         * turn smoke logging into the dominant renderer allocation.
         */
        int sampleCount = Math.min(Math.min(nodeCount, totalCount), VISIBLE_SECTION_DIAGNOSTIC_KEY_LIMIT);
        StringBuilder builder = new StringBuilder(sampleCount * 18 + 24);
        builder.append('[');
        for (int index = 0; index < sampleCount; index++) {
            if (index > 0) {
                builder.append(", ");
            }
            appendDiagnosticNode(builder, nodes[index]);
        }
        if (totalCount > sampleCount) {
            builder.append("...(").append(totalCount).append(" total)");
        }
        return builder.append(']').toString();
    }

    private static void appendDiagnosticNode(StringBuilder builder, long sectionNode) {
        builder.append('(')
                .append(SectionPos.x(sectionNode))
                .append(',')
                .append(SectionPos.y(sectionNode))
                .append(',')
                .append(SectionPos.z(sectionNode))
                .append(')');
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
        mutateScene(ingress -> ingress.onSectionDirtyWithNeighbors(sectionX, sectionY, sectionZ));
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
        return PENDING_CHUNK_REPLACEMENTS.contains(chunkX, chunkZ)
                || PENDING_RESIDENT_CHUNK_REPLACEMENTS.contains(chunkX, chunkZ)
                || PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.contains(chunkX, chunkZ);
    }

    public static void sectionDirtyWithNeighbors(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        sectionDirtyWithNeighbors(sectionX, sectionY, sectionZ);
    }

    public static void sectionRangeDirty(int sectionMinX, int sectionMinY, int sectionMinZ,
                                         int sectionMaxX, int sectionMaxY, int sectionMaxZ) {
        mutateScene(ingress -> ingress.onSectionRangeDirty(
                sectionMinX,
                sectionMinY,
                sectionMinZ,
                sectionMaxX,
                sectionMaxY,
                sectionMaxZ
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

    public static void blockStateChanged(BlockPos pos, boolean changed) {
        if (pos == null) {
            return;
        }
        mutateScene(ingress -> ingress.onBlockMutation(pos.getX(), pos.getY(), pos.getZ(), changed));
    }

    public static void blockStateChanged(ClientLevel level, BlockPos pos, boolean changed) {
        if (level == null || pos == null) {
            return;
        }
        if (!changed) {
            blockStateChanged(pos, false);
            return;
        }
        enqueueBlockDirtyRefreshes(level, pos);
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
        mutateScene(ingress -> ingress.onChunkPacketReplacement(pos.x(), pos.z()));
    }

    public static void chunkPacketReplaced(LevelChunk chunk) {
        if (!isClientRenderSceneChunk(chunk)) {
            return;
        }

        ChunkPos pos = chunk.getPos();
        ChunkKey chunkKey = new ChunkKey(pos.x(), pos.z());
        recordLoadedChunk(chunkKey);
        recordResidentRayGeometry(chunkKey, chunk);
        recordPacketGeneration(chunkKey);
        RendererFrameState frameState = FRAME_STATE.latest();
        if (frameState == null || !frameState.valid()) {
            PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.enqueue(
                    chunkKey, chunk, true, PENDING_CHUNK_SOURCE_PACKET
            );
            return;
        }
        if (ChunkColumnAdmission.admitsPacket(chunkKey, extractionTargetChunkColumns(), frameState)) {
            enqueueForegroundChunkReplacement(chunkKey, chunk, true, PENDING_CHUNK_SOURCE_PACKET);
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
        RendererClientLifecycle.removeChunk(pos.x(), pos.z());
        PENDING_CHUNK_REPLACEMENTS.discard(chunkKey);
        PENDING_RESIDENT_CHUNK_REPLACEMENTS.discard(chunkKey);
        PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.discard(chunkKey);
        removeBackgroundChunkInvalidation(chunkKey);
        forgetLoadedChunk(chunkKey);
        TERRAIN_RESIDENCY.removeChunkGeometry(chunkKey);
        removeResidentChunkKey(chunkKey);
        removeSnapshottedChunkKey(chunkKey);
        mutateScene(ingress -> ingress.onChunkUnload(pos.x(), pos.z()));
    }

    private static void flushPendingChunkReplacements(boolean bootstrapIngestionActive) {
        long start = System.nanoTime();
        int before = PENDING_CHUNK_REPLACEMENTS.pendingChunks();
        if (!PENDING_CHUNK_REPLACEMENTS.hasPending()) {
            TAKEOVER.recordForegroundChunkFlush(0L, before, before);
            return;
        }
        ExtractionTarget extractionTarget = extractionTarget();
        Set<SectionKey> extractionTargetKeys = extractionTarget.keys();
        int maxChunks = foregroundChunkSnapshotBudget(
                chunkSnapshotBudgetThisFrame(rendererBacklogSnapshot(), bootstrapIngestionActive),
                bootstrapIngestionActive,
                extractionTargetKeys
        );
        long deadlineNanos = flushDeadlineNanos(
                bootstrapIngestionActive
                        ? DEFAULT_LOADING_MAX_CHUNK_FLUSH_MICROS_PER_FRAME
                        : maxChunkFlushMicrosPerFrame()
        );
        RendererFrameState frameState = FRAME_STATE.latest();
        int processedChunks = 0;
        boolean deadlineReached = false;
        List<PendingChunk<LevelChunk>> drainedChunks = new ArrayList<>();
        long selectionStartNanos = RtTakeoverTimeline.edgeLoggingEnabled() ? System.nanoTime() : 0L;
        while (processedChunks < maxChunks) {
            PendingChunk<LevelChunk> chunk = PENDING_CHUNK_REPLACEMENTS.drainOne(frameState);
            if (chunk == null) {
                break;
            }
            drainedChunks.add(chunk);
            processedChunks++;
            if (processedChunks > 0 && System.nanoTime() >= deadlineNanos) {
                deadlineReached = true;
                break;
            }
        }
        if (selectionStartNanos != 0L) {
            TERRAIN_DIAGNOSTICS.addSelectionNanos(System.nanoTime() - selectionStartNanos);
        }
        for (PendingChunk<LevelChunk> chunk : drainedChunks) {
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    chunk.key(),
                    "chunkFlushSelected",
                    "bootstrap=" + bootstrapIngestionActive + ", pending=" + before
                            + ", selected=" + drainedChunks.size() + ", maxChunks=" + maxChunks
            );
        }
        flushPendingChunkReplacementBatch(drainedChunks, extractionTarget);
        TAKEOVER.recordForegroundChunkFlush(
                System.nanoTime() - start,
                before,
                PENDING_CHUNK_REPLACEMENTS.pendingChunks()
        );
        TERRAIN_DIAGNOSTICS.recordSmokeForegroundChunkFlush(
                start,
                before,
                processedChunks,
                maxChunks,
                extractionTargetKeys.size(),
                deadlineReached,
                processedChunks >= maxChunks,
                PENDING_CHUNK_REPLACEMENTS.pendingChunks()
        );
    }

    private static void flushPendingChunkReplacementBatch(
            List<PendingChunk<LevelChunk>> pendingChunks,
            ExtractionTarget extractionTarget
    ) {
        if (pendingChunks.isEmpty()) {
            return;
        }
        flushPendingForegroundSectionReplacementBatch(pendingChunks, extractionTarget);
    }

    private static void flushPendingForegroundSectionReplacementBatch(
            List<PendingChunk<LevelChunk>> pendingChunks,
            ExtractionTarget extractionTarget
    ) {
        Objects.requireNonNull(extractionTarget, "extractionTarget");
        List<ChunkSnapshot> snapshots = new ArrayList<>(pendingChunks.size());
        Set<SectionKey> requestedSectionKeys = new LinkedHashSet<>();
        Map<ChunkKey, Set<SectionKey>> targetSectionsByChunk = extractionTarget.sectionsByChunk();
        if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            TERRAIN_DIAGNOSTICS.addChunkIndexLookups(pendingChunks.size());
        }
        boolean bootstrapPending = renderReplacementBootstrapPending();
        for (PendingChunk<LevelChunk> pending : pendingChunks) {
            TERRAIN_DIAGNOSTICS.recordSmokePendingChunkSource(pending.sourceFlags());
            Set<SectionKey> requestedForChunk = targetSectionsByChunk.getOrDefault(pending.key(), Set.of());
            if (!requestedForChunk.isEmpty()) {
                if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                    TERRAIN_DIAGNOSTICS.addRequestedSections(requestedForChunk.size());
                }
                ForegroundReuseCoverage reuseCoverage = foregroundReuseCoverage(requestedForChunk);
                if (!pending.requiresSourceRefresh() && reuseCoverage.reusable()) {
                    TERRAIN_DIAGNOSTICS.recordSmokeForegroundResidentReuse(requestedForChunk.size());
                    RtForegroundAdmissionFlightRecorder.recordChunk(
                            pending.key(),
                            "foregroundSectionReuse",
                            "requestedSections=" + requestedForChunk.size()
                                    + ", coverage=" + reuseCoverage
                    );
                    continue;
                }
                if (pending.requiresSourceRefresh()) {
                    /*
                     * Packet replacement is a content generation, not a visibility hint. Retain
                     * one coalescing ticket per currently-owned section until LevelExtractor hands
                     * the matching immutable region to the dedicated source worker.
                     */
                    for (SectionKey key : requestedForChunk) {
                        PENDING_SECTION_REFRESHES.enqueue(
                                key,
                                pending.value(),
                                key.y(),
                                SceneUpdateBatch.sourceFlagsForChunkStreaming()
                        );
                    }
                }
                int ownedSources = 0;
                for (SectionKey key : requestedForChunk) {
                    if (ASYNC_FALLBACK_SNAPSHOT_PIPELINE.hasCurrentSource(key)) {
                        ownedSources++;
                    }
                }
                if (ownedSources != requestedForChunk.size()) {
                    /*
                     * This queue is an admission edge, not a polling mailbox.
                     *
                     * LevelExtractor owns immutable-region production and
                     * requestVisibleSectionsForImmutableSource marks the exact
                     * source-missing sections dirty on every extraction cycle.
                     * Re-enqueuing a chunk here cannot create a source; it only
                     * replays the same frustum ticket once per outer frame and
                     * starves the newly entered columns behind stale work.
                     *
                     * Dropping this one-shot chunk ticket is safe because source
                     * recovery remains attached to the section target. A packet
                     * mutation additionally owns the explicit per-section refresh
                     * tickets published above; it does not rely on vanilla to dirty
                     * still-nonempty packet sections.
                     */
                    RtForegroundAdmissionFlightRecorder.recordChunk(
                            pending.key(),
                            "foregroundSectionAwaitLevelExtractorSource",
                            "requestedSections=" + requestedForChunk.size()
                                    + ", ownedSources=" + ownedSources
                                    + ", phase=" + (bootstrapPending ? "bootstrap" : "active")
                                    + ", action=yieldToLevelExtractor"
                    );
                    if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                        TERRAIN_DIAGNOSTICS.recordYieldedToLevelExtractor();
                    }
                    continue;
                }
                RtForegroundAdmissionFlightRecorder.recordChunk(
                    pending.key(),
                    "foregroundSectionAwaitLevelExtractorSource",
                    "requestedSections=" + requestedForChunk.size()
                            + ", ownedSources=" + ownedSources
                            + ", phase=" + (bootstrapPending ? "bootstrap" : "active")
                            + ", action=awaitWorker"
                );
                continue;
            } else {
                if (shouldCarryForegroundChunkInvalidationToBackground(pending.requiresSourceRefresh())) {
                    /* A packet mutation remains relevant after its old view ticket expires. */
                    markBackgroundChunkInvalidation(pending.key(), true);
                } else {
                    /* A stale frustum ticket is not chunk content invalidation. */
                    RtForegroundAdmissionFlightRecorder.recordChunk(
                            pending.key(),
                            "foregroundChunkTicketRetired",
                            "reason=targetSuperseded, sourceFlags="
                                    + PendingChunk.sourceFlagsAsLogFragment(pending.sourceFlags())
                    );
                    if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                        TERRAIN_DIAGNOSTICS.recordSupersededVisibilityTicket();
                    }
                }
            }
        }
        if (!requestedSectionKeys.isEmpty()) {
            long publishStartNanos = RtTakeoverTimeline.edgeLoggingEnabled() ? System.nanoTime() : 0L;
            mutateScene(ingress -> ingress.onForegroundSectionSnapshotReplacements(
                    snapshots,
                    requestedSectionKeys
            ));
            if (publishStartNanos != 0L) {
                TERRAIN_DIAGNOSTICS.addPublishNanos(System.nanoTime() - publishStartNanos);
            }
            for (SectionKey key : requestedSectionKeys) {
                RtSceneCausalityRecorder.recordSection(
                        RtSceneCausalityRecorder.SCENE_PUBLISHED,
                        key,
                        -1L,
                        -1L,
                        snapshots.size(),
                        0
                );
                RtFirstFrontCausalityRecorder.recordSectionKey(
                        "bridgeSceneDatabasePublished",
                        key,
                        "batchChunks=" + snapshots.size()
                );
            }
        }
    }

    private static void flushPendingResidentChunkReplacements(boolean bootstrapIngestionActive) {
        long start = System.nanoTime();
        int before = PENDING_RESIDENT_CHUNK_REPLACEMENTS.pendingChunks();
        if (!PENDING_RESIDENT_CHUNK_REPLACEMENTS.hasPending()) {
            TAKEOVER.recordResidentChunkFlush(0L, before, before);
            return;
        }
        RendererUpdateLoop.BacklogSnapshot backlog = rendererBacklogSnapshot();
        int maxChunks = chunkSnapshotBudgetThisFrame(backlog, bootstrapIngestionActive);
        long deadlineNanos = flushDeadlineNanos(
                bootstrapIngestionActive
                        ? DEFAULT_LOADING_MAX_CHUNK_FLUSH_MICROS_PER_FRAME
                        : maxChunkFlushMicrosPerFrame()
        );
        RendererFrameState frameState = FRAME_STATE.latest();
        int processedChunks = 0;
        List<PendingChunk<LevelChunk>> drainedChunks = new ArrayList<>();
        while (processedChunks < maxChunks) {
            PendingChunk<LevelChunk> pending = PENDING_RESIDENT_CHUNK_REPLACEMENTS.drainOne(frameState);
            if (pending == null) {
                break;
            }
            drainedChunks.add(pending);
            processedChunks++;
            if (System.nanoTime() >= deadlineNanos) {
                break;
            }
        }
        flushPendingChunkReplacementBatch(drainedChunks, extractionTarget());
        TAKEOVER.recordResidentChunkFlush(
                System.nanoTime() - start,
                before,
                PENDING_RESIDENT_CHUNK_REPLACEMENTS.pendingChunks()
        );
    }

    private static void enqueueSectionRefresh(
            ClientLevel level,
            int sectionX,
            int sectionY,
            int sectionZ,
            int sourceFlags
    ) {
        if (level == null || !level.hasChunk(sectionX, sectionZ)) {
            return;
        }
        SectionKey key = new SectionKey(sectionX, sectionY, sectionZ);
        refreshResidentRayGeometrySection(level, key);
        TerrainResidencySnapshot residency = TERRAIN_RESIDENCY.snapshot();
        if (!shouldRetainSectionRefreshTicket(
                sourceFlags,
                VISIBLE_SECTION_TARGET.get().keys().contains(key),
                residency.containsResidentChunk(sectionX, sectionZ)
        )) {
            return;
        }
        try {
            LevelChunk chunk = level.getChunk(sectionX, sectionZ);
            int sectionIndex = chunk == null ? -1 : chunk.getSectionIndexFromSectionY(sectionY);
            if (chunk != null && sectionIndex >= 0 && sectionIndex < chunk.getSections().length) {
                PENDING_SECTION_REFRESHES.enqueue(key, chunk, sectionY, sourceFlags);
            }
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn(
                        "observation hook failed: hook=enqueueSectionRefresh, section=({}, {}, {}), failures={}",
                        sectionX,
                        sectionY,
                        sectionZ,
                        count,
                        throwable
                );
            }
        }
    }

    /**
     * A mutation in any still-loaded client chunk remains producer-owned even
     * while view and RT residency publications lag behind it. Ordinary
     * light/render dirtiness stays frustum-bounded so background lighting cannot
     * flood the authoritative content lane.
     */
    static boolean shouldRetainSectionRefreshTicket(
            int sourceFlags,
            boolean visible,
            boolean residentChunk
    ) {
        /*
         * Content mutation is a producer fact, not a view fact. The loaded
         * ClientLevel chunk check already happened before this policy; retain
         * the generation even if RT residency/view publication is one frame
         * behind. Visibility and residency only prioritize its capture.
         */
        return (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0
                || visible;
    }

    private static void flushPendingSectionRefreshes() {
        long start = System.nanoTime();
        int before = PENDING_SECTION_REFRESHES.pendingSections();
        if (!PENDING_SECTION_REFRESHES.hasPending()) {
            TAKEOVER.recordSectionRefreshFlush(0L, before, before);
            return;
        }
        int maxSections = dirtySectionRefreshBudgetThisFrame(rendererBacklogSnapshot());
        RendererFrameState frameState = FRAME_STATE.latest();
        for (PendingSectionRefresh<LevelChunk> refresh : PENDING_SECTION_REFRESHES.peek(maxSections, frameState)) {
            flushPendingSectionRefresh(refresh);
        }
        TAKEOVER.recordSectionRefreshFlush(
                System.nanoTime() - start,
                before,
                PENDING_SECTION_REFRESHES.pendingSections()
        );
    }

    private static void flushPendingSectionRefresh(PendingSectionRefresh<LevelChunk> refresh) {
        long currentMutationGeneration =
                ASYNC_FALLBACK_SNAPSHOT_PIPELINE.currentMutationGeneration(refresh.key());
        boolean generationOwned = refresh.mutationGeneration() > 0L
                && currentMutationGeneration >= refresh.mutationGeneration();
        RtForegroundAdmissionFlightRecorder.recordSection(
                refresh.key(),
                "sectionRefreshAwaitLevelExtractorSource",
                "generationOwned=" + generationOwned
                        + ", mutationGeneration=" + refresh.mutationGeneration()
                        + ", currentMutationGeneration=" + currentMutationGeneration
                        + ", sourceFlags=0x" + Integer.toHexString(refresh.sourceFlags())
                        + ", action=retainUntilGenerationAdmission"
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
                            chunkKey, chunk, false, PENDING_CHUNK_SOURCE_FRUSTUM_DISCOVERY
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
        Set<SectionKey> next = rtSourcePreparationSectionKeys();
        if (next.isEmpty()) {
            next = VISIBLE_SECTION_TARGET.get().keys();
        }
        ExtractionTarget previousTarget = RT_SOURCE_PREPARATION_TARGET.get();
        if (previousTarget.keys() == next) {
            return;
        }
        ExtractionTarget nextTarget;
        if (previousTarget.keys().equals(next)) {
            /*
             * Adopt the renderer's stable Set identity once. Without this
             * rebind, a content-equal final successor would rescan the full
             * resident set on every stationary frame.
             */
            RT_SOURCE_PREPARATION_TARGET.set(previousTarget.withKeysIdentity(next));
            return;
        } else if (next == VISIBLE_SECTION_TARGET.get().keys()) {
            /* The empty-generation fallback is exactly the published frustum ticket. */
            nextTarget = VISIBLE_SECTION_TARGET.get();
        } else {
            nextTarget = ExtractionTarget.from(next, previousTarget);
        }
        Set<SectionKey> previous = RT_SOURCE_PREPARATION_TARGET.getAndSet(nextTarget).keys();
        refreshEffectiveExtractionTarget();
        if (previous.equals(next)) {
            return;
        }
        Set<ChunkKey> targetColumns = foregroundColumnsRequiringAdmission(previous, next);
        RtTakeoverTimeline.logEdgeOnce(
                "rtSourcePreparation:" + next.hashCode(),
                "rtSourcePreparationPublished",
                "sections=" + next.size() + ", admissionColumns=" + targetColumns.size()
        );
        enqueueNewlyVisibleChunkColumns(targetColumns);
    }

    /**
     * Converts an RT build-generation change into the minimal source-admission
     * delta.  A native generation is allowed to change for BLAS/TLAS/material
     * scheduling reasons without Minecraft chunk content changing.  Replaying
     * every column from the new generation at that boundary turns dynamic view
     * motion into a full foreground voxel-rescan storm.
     *
     * <p>New vertical section keys are admitted even when their chunk column
     * already existed: Minecraft's frustum owns section, not column, lifetime.
     * Existing keys are re-admitted only if their renderer-owned source was
     * evicted.  Actual packet replacement remains the separate content-refresh
     * path and therefore cannot be hidden by this visibility deduplication.</p>
     */
    private static Set<ChunkKey> foregroundColumnsRequiringAdmission(
            Set<SectionKey> previousGeneration,
            Set<SectionKey> nextGeneration
    ) {
        Objects.requireNonNull(previousGeneration, "previousGeneration");
        Objects.requireNonNull(nextGeneration, "nextGeneration");
        Set<SectionKey> missingReusableSources = missingReusableForegroundSections(nextGeneration);
        LinkedHashSet<SectionKey> sectionsRequiringAdmission = new LinkedHashSet<>();
        for (SectionKey key : nextGeneration) {
            if (!previousGeneration.contains(key)
                    || missingReusableSources.contains(key)) {
                sectionsRequiringAdmission.add(key);
            }
        }
        return ChunkColumnAdmission.visibleColumns(sectionsRequiringAdmission);
    }

    /* Pure contract used by self-tests; production queries SceneDatabase only on generation changes. */
    static Set<ChunkKey> foregroundColumnsRequiringAdmission(
            Set<SectionKey> previousGeneration,
            Set<SectionKey> nextGeneration,
            Set<SectionKey> residentSourceSections
    ) {
        Objects.requireNonNull(previousGeneration, "previousGeneration");
        Objects.requireNonNull(nextGeneration, "nextGeneration");
        Objects.requireNonNull(residentSourceSections, "residentSourceSections");
        LinkedHashSet<SectionKey> sectionsRequiringAdmission = new LinkedHashSet<>();
        for (SectionKey key : nextGeneration) {
            if (!previousGeneration.contains(key) || !residentSourceSections.contains(key)) {
                sectionsRequiringAdmission.add(key);
            }
        }
        return ChunkColumnAdmission.visibleColumns(sectionsRequiringAdmission);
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
        return EFFECTIVE_EXTRACTION_TARGET.get();
    }

    /** Publishes one ticket only when the union content actually changes. */
    private static void refreshEffectiveExtractionTarget() {
        ExtractionTarget generation = RT_SOURCE_PREPARATION_TARGET.get();
        ExtractionTarget visible = VISIBLE_SECTION_TARGET.get();
        EFFECTIVE_EXTRACTION_TARGET.updateAndGet(previous ->
                stableEffectiveExtractionTarget(previous, generation, visible));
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
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(generation, "generation");
        Objects.requireNonNull(visible, "visible");
        ExtractionTarget next = generation.keys().isEmpty() ? visible : generation;
        return previous.equals(next) ? previous : next;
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
        if (VISIBLE_SECTION_TARGET.get().keys().contains(key)) {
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
        boolean alreadySnapshotted = SNAPSHOTTED_CHUNK_KEYS.contains(chunkKey);
        Set<SectionKey> requestedSections = extractionTarget().sectionsByChunk().getOrDefault(chunkKey, Set.of());
        ForegroundReuseCoverage reuseCoverage = foregroundReuseCoverage(requestedSections);
        boolean sourceStillResident = reuseCoverage.reusable();
        boolean residentPending = PENDING_RESIDENT_CHUNK_REPLACEMENTS.contains(chunkKey);
        boolean backgroundInvalidated = consumeBackgroundChunkInvalidation(chunkKey);
        boolean effectiveContentChanged = contentChanged || backgroundInvalidated;
        boolean foregroundPending = PENDING_CHUNK_REPLACEMENTS.contains(chunkKey);
        TERRAIN_DIAGNOSTICS.recordSmokeForegroundAdmissionDecision(
                requestedSections.size(),
                reuseCoverage,
                effectiveContentChanged,
                alreadySnapshotted,
                foregroundPending,
                residentPending
        );
        if (effectiveContentChanged) {
            recordForegroundPacketAdmission(chunkKey);
        }
        if (shouldPromoteResidentSnapshotToForeground(alreadySnapshotted, residentPending)) {
            PENDING_RESIDENT_CHUNK_REPLACEMENTS.discard(chunkKey);
            PENDING_CHUNK_REPLACEMENTS.enqueue(chunkKey, chunk, effectiveContentChanged, pendingSourceFlags);
            TERRAIN_OWNERSHIP.recordResidentPromotion();
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    chunkKey, "foregroundChunkAdmission", "action=promoteResidentPending"
            );
            return;
        }
        if (!shouldEnqueueChunkSnapshot(
                alreadySnapshotted,
                sourceStillResident,
                foregroundPending,
                residentPending,
                effectiveContentChanged
        )) {
            TERRAIN_DIAGNOSTICS.recordSmokeForegroundAdmissionResult(
                    false,
                    effectiveContentChanged,
                    alreadySnapshotted,
                    reuseCoverage,
                    foregroundPending || residentPending
            );
            if (alreadySnapshotted && sourceStillResident) {
                TERRAIN_OWNERSHIP.recordSourceReuse();
            }
            RtForegroundAdmissionFlightRecorder.recordChunk(
                    chunkKey,
                    "foregroundChunkAdmission",
                    "action=reuseOrAlreadyPending, alreadySnapshotted=" + alreadySnapshotted
                            + ", sourceStillResident=" + sourceStillResident
                            + ", coverage=" + reuseCoverage
                            + ", requestedSections=" + requestedSections.size()
                            + ", foregroundPending=" + PENDING_CHUNK_REPLACEMENTS.contains(chunkKey)
                            + ", residentPending=" + residentPending
                            + ", contentChanged=" + effectiveContentChanged
            );
            return;
        }
        PENDING_RESIDENT_CHUNK_REPLACEMENTS.discard(chunkKey);
        PENDING_CHUNK_REPLACEMENTS.enqueue(chunkKey, chunk, effectiveContentChanged, pendingSourceFlags);
        TERRAIN_DIAGNOSTICS.recordSmokeForegroundAdmissionResult(
                true,
                effectiveContentChanged,
                alreadySnapshotted,
                reuseCoverage,
                false
        );
        RtForegroundAdmissionFlightRecorder.recordChunk(
                chunkKey,
                "foregroundChunkAdmission",
                "action=enqueue, alreadySnapshotted=" + alreadySnapshotted
                        + ", sourceStillResident=" + sourceStillResident
                        + ", coverage=" + reuseCoverage
                        + ", requestedSections=" + requestedSections.size()
                        + ", residentPending=" + residentPending
                        + ", contentChanged=" + effectiveContentChanged
                        + ", pendingSources=" + PendingChunk.sourceFlagsAsLogFragment(pendingSourceFlags)
        );
        if (effectiveContentChanged) {
            TERRAIN_OWNERSHIP.recordContentAdmission();
        } else if (alreadySnapshotted) {
            TERRAIN_OWNERSHIP.recordReextractAfterEviction();
        } else {
            TERRAIN_OWNERSHIP.recordFirstAdmission();
        }
    }

    static boolean shouldEnqueueChunkSnapshot(
            boolean alreadySnapshotted,
            boolean sourceStillResident,
            boolean foregroundPending,
            boolean residentPending,
            boolean contentChanged
    ) {
        return contentChanged || ((!alreadySnapshotted || !sourceStillResident)
                && !foregroundPending && !residentPending);
    }

    /**
     * A view ticket that ages out before extraction must not masquerade as a
     * chunk-content change. Only packet-backed work is carried into the
     * background invalidation lane for later re-entry.
     */
    static boolean shouldCarryForegroundChunkInvalidationToBackground(boolean requiresSourceRefresh) {
        return requiresSourceRefresh;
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

    static boolean shouldEnqueueChunkSnapshot(
            boolean alreadySnapshotted,
            boolean foregroundPending,
            boolean residentPending,
            boolean contentChanged
    ) {
        return shouldEnqueueChunkSnapshot(
                alreadySnapshotted,
                true,
                foregroundPending,
                residentPending,
                contentChanged
        );
    }

    static boolean shouldPromoteResidentSnapshotToForeground(
            boolean alreadySnapshotted,
            boolean residentPending
    ) {
        return !alreadySnapshotted && residentPending;
    }

    private static void refreshResidentChunkWindow(RendererFrameState frameState) {
        if (frameState == null || !frameState.valid()) {
            return;
        }
        classifyDeferredChunkPackets(frameState);
        ChunkKey cameraChunk = new ChunkKey(
                blockToChunkCoord(frameState.cameraX()),
                blockToChunkCoord(frameState.cameraZ())
        );
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft == null ? null : minecraft.level;
        if (level == null) {
            return;
        }

        int scannedLoadedChunks = 0;
        int newlyQueuedResidentChunks = 0;
        int requestedRadius = minecraft.options == null
                ? MinecraftRenderDistancePolicy.DEFAULT_RENDER_DISTANCE_CHUNKS
                : Math.max(1, minecraft.options.renderDistance().get());
        ClientChunkCacheWindow cacheWindow = CLIENT_CHUNK_CACHE_WINDOW.get();
        int radius = cacheWindow.effectiveResidentRadius(requestedRadius);
        ExtractionTarget target = extractionTarget();
        for (ChunkKey key : TERRAIN_RESIDENCY.nextTruthProbeColumns(cameraChunk, radius)) {
            try {
                /*
                 * ClientLevel.hasChunk() always returns true in 26.2 and
                 * Level#getChunk may manufacture an empty placeholder. RT source
                 * ownership must use the cache's non-generating lookup, otherwise
                 * an unloaded column is committed as empty terrain.
                 */
                LevelChunk loadedChunk = level.getChunkSource().getChunk(
                        key.x(), key.z(), ChunkStatus.FULL, false
                );
                if (loadedChunk == null) {
                    continue;
                }
                recordResidentRayGeometry(key, loadedChunk);
                if (TERRAIN_RESIDENCY.loaded(key)) {
                    scannedLoadedChunks++;
                    if (target.sectionsByChunk().containsKey(key)) {
                        enqueueForegroundChunkReplacement(
                                key, loadedChunk, false, PENDING_CHUNK_SOURCE_FRUSTUM_DISCOVERY
                        );
                        newlyQueuedResidentChunks++;
                    }
                }
            } catch (RuntimeException | LinkageError throwable) {
                long count = HOOK_FAILURES.record();
                if (HOOK_FAILURES.shouldLog(count)) {
                    MCVulkanRT.LOGGER.warn(
                            "observation hook failed: hook=refreshResidentChunkWindow, chunk=({}, {}), failures={}",
                            key.x(), key.z(), count, throwable
                    );
                }
            }
        }
        Set<ChunkKey> visibleChunkKeys = VISIBLE_CHUNK_KEYS.get();
        TerrainResidencyCoordinator.Publication publication = TERRAIN_RESIDENCY.refresh(cameraChunk, radius);
        TerrainResidencySnapshot terrainResidency = publication.snapshot();
        Set<ChunkKey> immutableResidentChunkKeys = terrainResidency.residentChunks();
        int residentOnlyChunks = residentOnlyChunkCount(terrainResidency, visibleChunkKeys);
        RESIDENT_WINDOW_SNAPSHOT.set(new ResidentWindowSnapshot(
                scannedLoadedChunks,
                visibleChunkKeys.size(),
                residentOnlyChunks,
                terrainResidency.enteredChunks().size(),
                terrainResidency.retiredChunks().size(),
                newlyQueuedResidentChunks,
                requestedRadius,
                cacheWindow.known(),
                cacheWindow.radius(),
                cacheWindow.cameraOffsetX(cameraChunk),
                cacheWindow.cameraOffsetZ(cameraChunk)
        ));
        if (publication.changed()) {
            invokeScene(
                    "terrainResidency",
                    observation -> observation.onTerrainResidency(terrainResidency)
            );
        }
        /*
         * Presentation can advance to the next bounded successor while the
         * player and cache window remain stationary. Polling the immutable
         * generation here publishes that new extraction ticket on the next
         * frame; a residency delta still reaches Core first in the block above.
         */
        refreshRtSourcePreparationExtractionTarget();
    }

    /** Records the server-authoritative cache center after vanilla has applied its packet. */
    public static void clientChunkCacheCenterUpdated(int chunkX, int chunkZ) {
        CLIENT_CHUNK_CACHE_WINDOW.updateAndGet(previous -> previous.withCenter(new ChunkKey(chunkX, chunkZ)));
    }

    /** Records the server-authoritative cache radius after vanilla has resized storage. */
    public static void clientChunkCacheRadiusUpdated(int radius) {
        if (radius < 1) {
            throw new IllegalArgumentException("client chunk cache radius must be positive");
        }
        CLIENT_CHUNK_CACHE_WINDOW.updateAndGet(previous -> previous.withRadius(radius));
    }

    static ClientChunkCacheWindow clientChunkCacheWindowSnapshot() {
        return CLIENT_CHUNK_CACHE_WINDOW.get();
    }

    public static BridgeOwnershipSnapshot bridgeOwnershipSnapshot() {
        Set<ChunkKey> visible = VISIBLE_CHUNK_KEYS.get();
        TerrainResidencySnapshot terrainResidency = TERRAIN_RESIDENCY.snapshot();
        Set<ChunkKey> resident = terrainResidency.residentChunks();
        TerrainIngressOwnership.Snapshot ownership = TERRAIN_OWNERSHIP.snapshot();
        return new BridgeOwnershipSnapshot(
                visible.size(),
                resident.size(),
                residentOnlyChunkCount(terrainResidency, visible),
                SNAPSHOTTED_CHUNK_KEYS.size(),
                BACKGROUND_CHUNK_INVALIDATION_KEYS.size(),
                PENDING_CHUNK_REPLACEMENTS.pendingChunks(),
                PENDING_RESIDENT_CHUNK_REPLACEMENTS.pendingChunks(),
                PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.pendingChunks(),
                PENDING_SECTION_REFRESHES.pendingSections(),
                RESIDENT_WINDOW_SNAPSHOT.get(),
                backgroundPacketInvalidations.get(),
                backgroundDeferredInvalidations.get(),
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
        ResidentWindowSnapshot residentWindow = ownership.residentWindow();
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
        ResidentOnlyChunkCountCache cached = RESIDENT_ONLY_CHUNK_COUNT_CACHE.get();
        if (cached != null
                && cached.terrainResidency() == terrainResidency
                && cached.visibleChunkKeys() == visibleChunkKeys) {
            return cached.count();
        }
        int overlap = 0;
        for (ChunkKey key : visibleChunkKeys) {
            if (terrainResidency.containsResidentChunk(key.x(), key.z())) {
                overlap++;
            }
        }
        int count = terrainResidency.residentChunks().size() - overlap;
        RESIDENT_ONLY_CHUNK_COUNT_CACHE.set(
                new ResidentOnlyChunkCountCache(terrainResidency, visibleChunkKeys, count)
        );
        return count;
    }

    private record ResidentOnlyChunkCountCache(
            TerrainResidencySnapshot terrainResidency,
            Set<ChunkKey> visibleChunkKeys,
            int count
    ) {
        private ResidentOnlyChunkCountCache {
            Objects.requireNonNull(terrainResidency, "terrainResidency");
            Objects.requireNonNull(visibleChunkKeys, "visibleChunkKeys");
            if (count < 0) {
                throw new IllegalArgumentException("resident-only chunk count must not be negative");
            }
        }
    }

    private static void classifyDeferredChunkPackets(RendererFrameState frameState) {
        Set<ChunkKey> admittedKeys = ChunkColumnAdmission.foregroundColumnsAfterCameraAvailable(
                PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.snapshotKeys(),
                VISIBLE_CHUNK_KEYS.get(),
                frameState
        );
        classifyDeferredChunkPackets(admittedKeys, admittedKeys, frameState);
    }

    private static void classifyDeferredChunkPackets(Set<ChunkKey> admittedKeys, RendererFrameState frameState) {
        classifyDeferredChunkPackets(admittedKeys, Set.of(), frameState);
    }

    private static void classifyDeferredChunkPackets(
            Set<ChunkKey> admittedKeys,
            Set<ChunkKey> bootstrapForegroundKeys,
            RendererFrameState frameState
    ) {
        while (PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.hasPending()) {
            PendingChunk<LevelChunk> pending = PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.drainOne(frameState);
            if (pending == null) {
                break;
            }
            if (admittedKeys.contains(pending.key()) && bootstrapForegroundKeys.contains(pending.key())) {
                enqueueForegroundChunkReplacement(
                        pending.key(),
                        pending.value(),
                        true,
                        pending.sourceFlags() | PENDING_CHUNK_SOURCE_DEFERRED_PACKET
                );
            } else {
                markBackgroundChunkInvalidation(pending.key(), true);
            }
        }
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
                PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS.snapshotKeys(),
                playerChunk
        );
        classifyDeferredChunkPackets(
                bootstrapForegroundKeys,
                bootstrapForegroundKeys,
                RendererFrameState.unavailable()
        );
        flushPendingChunkReplacements(true);
        flushPendingSectionRefreshes();
    }

    private static void removeResidentChunkKey(ChunkKey chunkKey) {
        TERRAIN_RESIDENCY.unloaded(Objects.requireNonNull(chunkKey, "chunkKey"));
    }

    private static void recordLoadedChunk(ChunkKey chunkKey) {
        TERRAIN_RESIDENCY.loaded(Objects.requireNonNull(chunkKey, "chunkKey"));
    }

    private static void forgetLoadedChunk(ChunkKey chunkKey) {
        TERRAIN_RESIDENCY.unloaded(Objects.requireNonNull(chunkKey, "chunkKey"));
    }

    private static void addSnapshottedChunkKey(ChunkKey chunkKey) {
        SNAPSHOTTED_CHUNK_KEYS.add(chunkKey);
    }

    private static void removeSnapshottedChunkKey(ChunkKey chunkKey) {
        SNAPSHOTTED_CHUNK_KEYS.remove(chunkKey);
    }

    private static void markBackgroundChunkInvalidation(ChunkKey chunkKey, boolean deferred) {
        Objects.requireNonNull(chunkKey, "chunkKey");
        BACKGROUND_CHUNK_INVALIDATION_KEYS.add(chunkKey);
        if (deferred) {
            backgroundDeferredInvalidations.incrementAndGet();
        } else {
            backgroundPacketInvalidations.incrementAndGet();
        }
    }

    private static void recordPacketGeneration(ChunkKey chunkKey) {
        latestPacketGenerationByChunk.put(
                Objects.requireNonNull(chunkKey, "chunkKey"),
                nextPacketGeneration.incrementAndGet()
        );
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
        Long generation = latestPacketGenerationByChunk.get(chunkKey);
        Long previouslyAdmittedGeneration = generation == null
                ? admittedPacketGenerationByChunk.get(chunkKey)
                : admittedPacketGenerationByChunk.put(chunkKey, generation);
        PacketAdmissionKind kind = classifyPacketAdmission(generation, previouslyAdmittedGeneration);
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
        return BACKGROUND_CHUNK_INVALIDATION_KEYS.remove(chunkKey);
    }

    private static void removeBackgroundChunkInvalidation(ChunkKey chunkKey) {
        BACKGROUND_CHUNK_INVALIDATION_KEYS.remove(chunkKey);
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
        if (PENDING_CHUNK_REPLACEMENTS.pendingChunks() > 0 || effectiveBacklog.isCpuBackpressured()) {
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

    private static void enqueueBlockDirtyRefreshes(ClientLevel level, BlockPos pos) {
        if (level == null || pos == null) {
            return;
        }
        for (SectionKey key : dirtySectionKeysForBlockMutation(pos)) {
            enqueueSectionRefresh(
                    level,
                    key.x(),
                    key.y(),
                    key.z(),
                    SceneUpdateBatch.sourceFlagsForBlockMutation()
            );
        }
    }

    static List<SectionKey> dirtySectionKeysForBlockMutation(BlockPos pos) {
        Objects.requireNonNull(pos, "pos");
        LinkedHashSet<SectionKey> keys = new LinkedHashSet<>(8);
        /*
         * Match LevelExtractor.setBlockDirty: vanilla dirties the block-space
         * 3x3x3 neighborhood and converts each coordinate to a section. Most
         * edits therefore refresh one section; only edits on section boundaries
         * fan out to the physically affected adjacent sections. The previous RT
         * 3x3x3-section flood made a single dig enqueue 27 refreshes, delaying the
         * very light/material updates it was trying to preserve.
         */
        for (long z = (long) pos.getZ() - 1L; z <= (long) pos.getZ() + 1L; z++) {
            for (long x = (long) pos.getX() - 1L; x <= (long) pos.getX() + 1L; x++) {
                for (long y = (long) pos.getY() - 1L; y <= (long) pos.getY() + 1L; y++) {
                    keys.add(new SectionKey(
                            blockToSectionCoord(x),
                            blockToSectionCoord(y),
                            blockToSectionCoord(z)
                    ));
                }
            }
        }
        return List.copyOf(keys);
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

    /** Required scene transitions fail visibly; they are not best-effort telemetry. */
    private static void mutateScene(SceneIngressCall call) {
        call.accept(MCVulkanRT.sceneObservations());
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
    private interface SceneIngressCall {
        void accept(RendererSceneObservationPort observation);
    }

    @FunctionalInterface
    private interface FrameCall {
        void accept(RendererFrameObservationPort observation);
    }

    private static void invokeScene(String hookName, SceneCall call) {
        try {
            call.accept(MCVulkanRT.sceneObservations());
        } catch (RuntimeException | LinkageError throwable) {
            long count = HOOK_FAILURES.record();
            if (HOOK_FAILURES.shouldLog(count)) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook={}, failures={}", hookName, count, throwable);
            }
        }
    }

    @FunctionalInterface
    private interface SceneCall {
        void accept(RendererSceneObservationPort observation);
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

    public record ResidentWindowSnapshot(
            int scannedLoadedChunks,
            int visibleChunks,
            int residentOnlyChunks,
            int enteredChunks,
            int leftChunks,
            int newlyQueuedResidentChunks,
            int requestedRadius,
            boolean cacheWindowKnown,
            int cacheRadius,
            int cacheCenterDeltaX,
            int cacheCenterDeltaZ
    ) {
        public ResidentWindowSnapshot {
            if (scannedLoadedChunks < 0 || visibleChunks < 0 || residentOnlyChunks < 0
                    || enteredChunks < 0 || leftChunks < 0 || newlyQueuedResidentChunks < 0
                    || requestedRadius < 0 || cacheRadius < -1) {
                throw new IllegalArgumentException("resident window counts must not be negative");
            }
        }

        static ResidentWindowSnapshot empty() {
            return new ResidentWindowSnapshot(0, 0, 0, 0, 0, 0, 0, false, -1, 0, 0);
        }
    }

    /** Immutable server packet state used to bound camera-centered RT residency. */
    static record ClientChunkCacheWindow(ChunkKey center, int radius) {
        ClientChunkCacheWindow {
            if (radius < -1) {
                throw new IllegalArgumentException("client chunk cache radius must be >= -1");
            }
        }

        static ClientChunkCacheWindow empty() {
            return new ClientChunkCacheWindow(null, -1);
        }

        boolean known() {
            return center != null && radius >= 1;
        }

        ClientChunkCacheWindow withCenter(ChunkKey nextCenter) {
            return new ClientChunkCacheWindow(Objects.requireNonNull(nextCenter, "nextCenter"), radius);
        }

        ClientChunkCacheWindow withRadius(int nextRadius) {
            if (nextRadius < 1) {
                throw new IllegalArgumentException("client chunk cache radius must be positive");
            }
            return new ClientChunkCacheWindow(center, nextRadius);
        }

        int effectiveResidentRadius(int requestedRadius) {
            if (requestedRadius < 1) {
                throw new IllegalArgumentException("requested resident radius must be positive");
            }
            return radius >= 1 ? Math.min(requestedRadius, radius) : requestedRadius;
        }

        int cameraOffsetX(ChunkKey cameraChunk) {
            return center == null ? 0 : Math.toIntExact((long) cameraChunk.x() - center.x());
        }

        int cameraOffsetZ(ChunkKey cameraChunk) {
            return center == null ? 0 : Math.toIntExact((long) cameraChunk.z() - center.z());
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
            ResidentWindowSnapshot residentWindow,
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
