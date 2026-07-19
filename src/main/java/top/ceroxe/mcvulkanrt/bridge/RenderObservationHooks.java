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
import top.ceroxe.mcvulkanrt.renderer.CameraFluidMedium;
import top.ceroxe.mcvulkanrt.renderer.DynamicRenderScene;
import top.ceroxe.mcvulkanrt.renderer.FastInverseSqrt;
import top.ceroxe.mcvulkanrt.renderer.MinecraftEnvironmentSceneAdapter;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;
import top.ceroxe.mcvulkanrt.renderer.MinecraftRenderDistancePolicy;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.MinecraftSkySceneAdapter;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameEnvironment;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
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
import top.ceroxe.mcvulkanrt.renderer.VanillaLightmapState;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.RtSectionGeometryParityRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMesher;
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
public final class RenderObservationHooks {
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
    private static final AtomicLong hookErrors = new AtomicLong();
    private static final AtomicLong levelFrameStates = new AtomicLong();
    private static final AtomicLong lightmapStates = new AtomicLong();
    private static final AtomicLong backgroundPacketInvalidations = new AtomicLong();
    private static final AtomicLong backgroundDeferredInvalidations = new AtomicLong();
    /* Packet ingress and foreground admission are separate timelines. */
    private static final AtomicLong nextPacketGeneration = new AtomicLong();
    private static final ConcurrentHashMap<ChunkKey, Long> latestPacketGenerationByChunk =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ChunkKey, Long> admittedPacketGenerationByChunk =
            new ConcurrentHashMap<>();
    private static final AtomicLong smokePacketIngresses = new AtomicLong();
    private static final AtomicLong smokeForegroundFreshPacketAdmissions = new AtomicLong();
    private static final AtomicLong smokeForegroundDuplicatePacketAdmissions = new AtomicLong();
    private static final AtomicLong smokeForegroundMissingPacketAdmissions = new AtomicLong();
    private static final AtomicLong foregroundFirstAdmissions = new AtomicLong();
    private static final AtomicLong foregroundContentAdmissions = new AtomicLong();
    private static final AtomicLong foregroundReextractAfterEviction = new AtomicLong();
    private static final AtomicLong foregroundSourceReuses = new AtomicLong();
    private static final AtomicLong foregroundResidentPromotions = new AtomicLong();
    /*
     * A foreground chunk is admitted long before its voxel extraction runs.
     * Keep the decision ledger separate from the extraction ledger so smoke
     * can prove whether pressure originates in content refresh, missing
     * renderer coverage, or merely queue coalescing.  These counters are
     * exchanged once per smoke second and never emit per-chunk text.
     */
    private static final AtomicLong smokeAdmissionDecisions = new AtomicLong();
    private static final AtomicLong smokeAdmissionRequestedSections = new AtomicLong();
    private static final AtomicLong smokeAdmissionEmptyTickets = new AtomicLong();
    private static final AtomicLong smokeAdmissionContentChanged = new AtomicLong();
    private static final AtomicLong smokeAdmissionAlreadySnapshotted = new AtomicLong();
    private static final AtomicLong smokeAdmissionForegroundPending = new AtomicLong();
    private static final AtomicLong smokeAdmissionResidentPending = new AtomicLong();
    private static final AtomicLong smokeAdmissionResidentSourceCoverage = new AtomicLong();
    private static final AtomicLong smokeAdmissionRetainedOutputCoverage = new AtomicLong();
    private static final AtomicLong smokeAdmissionNoCoverage = new AtomicLong();
    private static final AtomicLong smokeAdmissionEnqueuedContent = new AtomicLong();
    private static final AtomicLong smokeAdmissionEnqueuedFirst = new AtomicLong();
    private static final AtomicLong smokeAdmissionEnqueuedCoverageMissing = new AtomicLong();
    private static final AtomicLong smokeAdmissionSkippedCoverageReuse = new AtomicLong();
    private static final AtomicLong smokeAdmissionSkippedPending = new AtomicLong();
    private static final AtomicLong bootstrapPinClears = new AtomicLong();
    private static final AtomicLong lightRefreshesCoveredByPendingChunkSnapshots = new AtomicLong();
    private static final AtomicLong COMPILED_MESH_WINDOW_START_NANOS = new AtomicLong();
    private static final AtomicLong compiledMeshSections = new AtomicLong();
    private static final AtomicLong compiledMeshLayers = new AtomicLong();
    private static final AtomicLong compiledMeshVertices = new AtomicLong();
    private static final AtomicLong compiledMeshIndices = new AtomicLong();
    private static final AtomicLong compiledMeshVertexBytes = new AtomicLong();
    private static final AtomicLong compiledMeshIndexBytes = new AtomicLong();
    private static final AtomicLong compiledSnapshotProduced = new AtomicLong();
    private static final AtomicLong compiledSnapshotPublished = new AtomicLong();
    private static final AtomicLong compiledSnapshotPreflightRejected = new AtomicLong();
    private static final AtomicLong compiledSnapshotRejectedEmptyTicket = new AtomicLong();
    private static final AtomicLong compiledSnapshotRejectedVisible = new AtomicLong();
    private static final AtomicLong compiledSnapshotRejectedResident = new AtomicLong();
    private static final AtomicLong compiledSnapshotRejectedOutsideRtRange = new AtomicLong();
    private static final AtomicLong compiledSnapshotRejectedMaxChebyshevDistance = new AtomicLong();
    private static final ConcurrentHashMap<SectionKey, Long> smokeRejectedVisibleFrameSequences =
            new ConcurrentHashMap<>();
    private static final int MAX_SMOKE_REJECTED_VISIBLE_KEYS = 8192;
    private static final AtomicLong compiledSnapshotRejected = new AtomicLong();
    private static final AtomicLong compiledSnapshotGenerationChanged = new AtomicLong();
    private static final AtomicLong compiledSnapshotFailures = new AtomicLong();
    private static final AtomicLong compiledSnapshotNanos = new AtomicLong();
    private static final AtomicLong compiledSnapshotPayloadBytes = new AtomicLong();
    /* Correlates ACTIVE mutable-chunk fallbacks with later immutable compiler output. */
    private static final ConcurrentHashMap<SectionKey, Long> ACTIVE_FALLBACK_AWAITING_COMPILED_SOURCE =
            new ConcurrentHashMap<>();
    private static final int MAX_ACTIVE_FALLBACK_AWAITING_COMPILED_SOURCES = 8_192;
    private static final AtomicLong activeFallbackAwaitingCompiledSource = new AtomicLong();
    private static final AtomicLong activeFallbackCompiledSourceMatched = new AtomicLong();
    private static final AtomicLong activeFallbackCompiledSourceLatencyNanos = new AtomicLong();
    private static final AtomicLong activeFallbackCompiledSourceMaxLatencyNanos = new AtomicLong();
    /* Render-thread-owned smoke aggregate; disabled mode performs no counter work or I/O. */
    private static long smokeForegroundWindowStartNanos;
    private static long smokeForegroundFlushes;
    private static long smokeForegroundPendingAtStart;
    private static long smokeForegroundDrainedChunks;
    private static long smokeForegroundRequestedSections;
    private static long smokeForegroundExtractedChunks;
    private static long smokeForegroundChunkIndexLookups;
    private static long smokeForegroundFallbackSections;
    private static long smokeForegroundFallbackResidentSourceHits;
    private static long smokeForegroundFallbackResidentSourceMisses;
    private static long smokeForegroundBootstrapFallbackSections;
    private static long smokeForegroundActiveFallbackSections;
    private static long smokeForegroundContentRefreshFallbackSections;
    private static long smokeForegroundVisibilityFallbackSections;
    private static long smokeForegroundFallbackInboxPayloadSections;
    private static long smokeForegroundResidentReuseSections;
    private static long smokeForegroundEstimatedBlockVisits;
    private static long smokeCompiledInboxDrainCalls;
    private static long smokeCompiledInboxTargetSections;
    private static long smokeCompiledInboxHits;
    private static long smokeCompiledInboxMisses;
    private static int smokeCompiledInboxStalePending;
    private static int smokeCompiledInboxPending;
    private static long smokeForegroundExtractionNanos;
    private static long smokeForegroundSelectionNanos;
    private static long smokeForegroundPublishNanos;
    private static long smokeForegroundPreviouslyWorkerRejectedSections;
    private static long smokeForegroundMaxWorkerRejectionAgeFrames;
    private static long smokeForegroundFlushNanos;
    private static long smokeForegroundPendingPacketSources;
    private static long smokeForegroundPendingFrustumSources;
    private static long smokeForegroundPendingDeferredSources;
    private static long smokeForegroundPendingUnknownSources;
    private static long smokeForegroundTimeDeferrals;
    private static long smokeForegroundCountDeferrals;
    private static long smokeForegroundYieldedToLevelExtractor;
    private static long smokeForegroundSupersededVisibilityTickets;
    private static int smokeForegroundPendingAfter;
    private static long smokeLastForegroundFirstAdmissions;
    private static long smokeLastForegroundContentAdmissions;
    private static long smokeLastForegroundReextractAfterEviction;
    private static long smokeLastForegroundSourceReuses;
    private static long smokeLastForegroundResidentPromotions;
    /*
     * LevelRenderer's FrameGraphBuilder.execute contains vanilla sky, terrain,
     * feature, weather and post-chain raster work.  Keep this measurement
     * separate from bridge/RT timing so a future short-circuit decision is
     * backed by the exact work it would remove rather than the coarse outer
     * GameRenderer stage.
     */
    private static long vanillaWorldFrameGraphStartNanos;
    private static long smokeVanillaWorldFrameGraphWindowStartNanos;
    private static long smokeVanillaWorldFrameGraphCalls;
    private static long smokeVanillaWorldFrameGraphNanos;
    private static long smokeVanillaWorldFrameGraphMaxNanos;
    /* Per-LevelRenderer invocation marker: avoids presenting the same RT frame twice. */
    private static final ThreadLocal<Boolean> RT_OWNED_WORLD_FRAME_GRAPH = ThreadLocal.withInitial(() -> false);
    private static final AtomicReference<ResidentWindowSnapshot> RESIDENT_WINDOW_SNAPSHOT =
            new AtomicReference<>(ResidentWindowSnapshot.empty());
    private static final AtomicReference<ResidentOnlyChunkCountCache> RESIDENT_ONLY_CHUNK_COUNT_CACHE =
            new AtomicReference<>();
    /* Server packets, not the local Options slider, own this cache window. */
    private static final AtomicReference<ClientChunkCacheWindow> CLIENT_CHUNK_CACHE_WINDOW =
            new AtomicReference<>(ClientChunkCacheWindow.empty());
    private static final AtomicReference<RendererFrameState> LATEST_FRAME_STATE =
            new AtomicReference<>(RendererFrameState.unavailable());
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
    private static final PendingChunkReplacements<LevelChunk> PENDING_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final PendingChunkReplacements<LevelChunk> PENDING_RESIDENT_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final PendingChunkReplacements<LevelChunk> PENDING_UNCLASSIFIED_CHUNK_REPLACEMENTS =
            new PendingChunkReplacements<>();
    private static final PendingSectionRefreshes<LevelChunk> PENDING_SECTION_REFRESHES =
            new PendingSectionRefreshes<>();
    private static final RtTakeoverBridgeTelemetry TAKEOVER_BRIDGE_TELEMETRY =
            new RtTakeoverBridgeTelemetry();
    private static final AtomicReference<RtTakeoverBridgeTelemetry.Snapshot> COMPLETED_TAKEOVER_BRIDGE_FRAME =
            new AtomicReference<>(TAKEOVER_BRIDGE_TELEMETRY.snapshot());
    private static final Vector3f MC_FORWARD = new Vector3f(0.0F, 0.0F, -1.0F);
    private static final Vector3f MC_LEFT = new Vector3f(-1.0F, 0.0F, 0.0F);
    private static final Vector3f MC_UP = new Vector3f(0.0F, 1.0F, 0.0F);

    private RenderObservationHooks() {
    }

    public static void frameStart(boolean tick) {
        RtTakeoverBridgeTelemetry.Snapshot completedBridgeFrame =
                TAKEOVER_BRIDGE_TELEMETRY.beginFrame(MinecraftRenderFrameTiming.currentFrameSequence());
        COMPLETED_TAKEOVER_BRIDGE_FRAME.set(completedBridgeFrame);
        publishBridgeFrame(completedBridgeFrame);
        MinecraftRenderDistancePolicy.applyDefault(Minecraft.getInstance());
        SectionMesher.enableMinecraftFluidOcclusionShapes();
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
        LATEST_FRAME_STATE.set(RendererFrameState.unavailable());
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
        smokePacketIngresses.set(0L);
        smokeForegroundFreshPacketAdmissions.set(0L);
        smokeForegroundDuplicatePacketAdmissions.set(0L);
        smokeForegroundMissingPacketAdmissions.set(0L);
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
        ACTIVE_FALLBACK_AWAITING_COMPILED_SOURCE.clear();
        activeFallbackAwaitingCompiledSource.set(0L);
        activeFallbackCompiledSourceMatched.set(0L);
        activeFallbackCompiledSourceLatencyNanos.set(0L);
        activeFallbackCompiledSourceMaxLatencyNanos.set(0L);
        lastVisibleSectionPublication = VisibleSectionPublication.empty();
        lastVisibleSectionClassification = emptyVisibleSectionClassification();
        lightRefreshesCoveredByPendingChunkSnapshots.set(0L);
        TAKEOVER_BRIDGE_TELEMETRY.reset();
        RtForegroundAdmissionFlightRecorder.reset();
        RtFirstFrontCausalityRecorder.reset();
        RtSceneCausalityRecorder.reset();
        SectionLifecycleFlightRecorder.reset();
        RtSectionGeometryParityRecorder.reset();
        COMPLETED_TAKEOVER_BRIDGE_FRAME.set(TAKEOVER_BRIDGE_TELEMETRY.snapshot());
        publishBridgeFrame(RtTakeoverBridgeTelemetry.Snapshot.empty());
        VanillaSubmitCaptureContext.frameStart();
        invokeFrame(lifecycleEdge, RendererFrameObservationPort::onObservedWorldChanged);
    }

    public static void textureAnimationsTick() {
        try {
            VanillaMaterialExtractor.advanceAnimations();
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            flushCompiledForegroundSectionSnapshots();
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
            publishBridgeFrame(TAKEOVER_BRIDGE_TELEMETRY.snapshot());
            invokeFrame("frameEnd", renderer -> renderer.onObservedFrameEnd());
        } finally {
            MinecraftRenderFrameTiming.endStage(MinecraftRenderFrameTiming.Stage.FRAME_END_RT_CORE);
        }
    }

    /** Marks the original LevelRenderer frame-graph execution boundary. */
    public static void vanillaWorldFrameGraphBegin() {
        if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            vanillaWorldFrameGraphStartNanos = System.nanoTime();
        }
    }

    /**
     * Records actual vanilla world-raster cost once per smoke second. This
     * method is observation-only; it always runs the original frame graph.
     */
    public static void vanillaWorldFrameGraphEnd() {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long started = vanillaWorldFrameGraphStartNanos;
        vanillaWorldFrameGraphStartNanos = 0L;
        if (started == 0L) {
            return;
        }
        long now = System.nanoTime();
        long elapsed = Math.max(0L, now - started);
        if (smokeVanillaWorldFrameGraphWindowStartNanos == 0L) {
            smokeVanillaWorldFrameGraphWindowStartNanos = now;
        }
        smokeVanillaWorldFrameGraphCalls++;
        smokeVanillaWorldFrameGraphNanos += elapsed;
        smokeVanillaWorldFrameGraphMaxNanos = Math.max(smokeVanillaWorldFrameGraphMaxNanos, elapsed);
        if (now - smokeVanillaWorldFrameGraphWindowStartNanos < 1_000_000_000L) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "vanillaWorldFrameGraph",
                "windowMs=" + (now - smokeVanillaWorldFrameGraphWindowStartNanos) / 1_000_000L
                        + ", calls=" + smokeVanillaWorldFrameGraphCalls
                        + ", totalMicros=" + smokeVanillaWorldFrameGraphNanos / 1_000L
                        + ", avgMicros=" + smokeVanillaWorldFrameGraphNanos
                                / Math.max(1L, smokeVanillaWorldFrameGraphCalls) / 1_000L
                        + ", maxMicros=" + smokeVanillaWorldFrameGraphMaxNanos / 1_000L
        );
        smokeVanillaWorldFrameGraphWindowStartNanos = now;
        smokeVanillaWorldFrameGraphCalls = 0L;
        smokeVanillaWorldFrameGraphNanos = 0L;
        smokeVanillaWorldFrameGraphMaxNanos = 0L;
    }

    private static void flushCompiledForegroundSectionSnapshots() {
        ExtractionTarget extractionTarget = extractionTarget();
        PackedSectionMembership target = immutableSourceDrainTarget(extractionTarget.membership());
        ASYNC_FALLBACK_SNAPSHOT_PIPELINE.reconcileTarget(target);
        CompiledSectionSnapshotInbox.DrainResult drainResult = COMPILED_SECTION_SNAPSHOT_INBOX.drain(target);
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
        recordSmokeCompiledInboxDrain(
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
                        long count = hookErrors.incrementAndGet();
                        if (count <= 4L || count % ERROR_LOG_INTERVAL == 0L) {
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
        TAKEOVER_BRIDGE_TELEMETRY.recordTerrainPrepare(System.nanoTime() - start);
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
            TAKEOVER_BRIDGE_TELEMETRY.recordBootstrapPump(System.nanoTime() - start);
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
        RT_OWNED_WORLD_FRAME_GRAPH.set(false);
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
            boolean renderBlockEntities
    ) {
        long sequence = levelFrameStates.incrementAndGet();
        if (cameraRenderState == null || targetWidth <= 0 || targetHeight <= 0) {
            LATEST_FRAME_STATE.set(RendererFrameState.unavailable(sequence));
            invokeFrame("levelRendererFrameState.unavailable", renderer ->
                    renderer.onObservedLevelFrameState(RendererFrameState.unavailable(sequence))
            );
            return;
        }

        Vec3 cameraPos = cameraRenderState.pos;
        CameraBasis cameraBasis = CameraBasis.fromOrientation(cameraRenderState.orientation);
        Matrix4fc cameraProjectionMatrix = cameraRenderState.projectionMatrix;
        if (cameraPos == null || cameraBasis == null || cameraProjectionMatrix == null) {
            LATEST_FRAME_STATE.set(RendererFrameState.unavailable(sequence));
            invokeFrame("levelRendererFrameState.missingCamera", renderer ->
                    renderer.onObservedLevelFrameState(RendererFrameState.unavailable(sequence))
            );
            return;
        }

        RendererFrameState frameState = new RendererFrameState(
                sequence,
                true,
                targetWidth,
                targetHeight,
                cameraPos.x,
                cameraPos.y,
                cameraPos.z,
                cameraRenderState.xRot,
                cameraRenderState.yRot,
                cameraBasis.forward.x(),
                cameraBasis.forward.y(),
                cameraBasis.forward.z(),
                cameraBasis.right.x(),
                cameraBasis.right.y(),
                cameraBasis.right.z(),
                cameraBasis.up.x(),
                cameraBasis.up.y(),
                cameraBasis.up.z(),
                cameraProjectionMatrix.m00(),
                cameraProjectionMatrix.m11(),
                cameraProjectionMatrix.m22(),
                cameraProjectionMatrix.m23(),
                cameraProjectionMatrix.m32(),
                cameraProjectionMatrix.m33(),
                cameraFluidMedium(cameraPos),
                frameEnvironment,
                renderBlockOutline,
                renderBlockEntities
        );
        LATEST_FRAME_STATE.set(frameState);
        refreshResidentChunkWindow(frameState);
        logCameraProbe(frameState, cameraRenderState, levelModelViewMatrix);
        SmokeCameraRaycastProbe.afterFrameState(frameState);
        SmokeRtRayCoverageProbe.recordFrameState(frameState);
        invokeFrame("levelRendererFrameState", renderer -> renderer.onObservedLevelFrameState(frameState));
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
                previousVisibleTarget.membership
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
                        RtSceneCausalityRecorder.MC_VISIBLE,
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
                        SectionLifecycleFlightRecorder.SOURCE_VANILLA_COMPILE,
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
                    recordActiveFallbackCompiledSourceArrival(key);
                }
                SectionLifecycleFlightRecorder.record(
                        published
                                ? SectionLifecycleFlightRecorder.STAGE_SOURCE_PUBLISHED
                                : SectionLifecycleFlightRecorder.STAGE_SOURCE_REJECTED,
                        SectionLifecycleFlightRecorder.SOURCE_VANILLA_COMPILE,
                        published
                                ? SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED
                                : SectionLifecycleFlightRecorder.OUTCOME_STALE,
                        snapshot, -1L, -1L, -1L, 0,
                        COMPILED_SECTION_SNAPSHOT_INBOX.pendingSnapshots(), ticketChanged ? 1L : 0L
                );
                if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                    if (ticketChanged) {
                        compiledSnapshotGenerationChanged.incrementAndGet();
                    }
                    RtSectionGeometryParityRecorder.recordWorkerSnapshot(snapshot);
                    compiledSnapshotProduced.incrementAndGet();
                    (published ? compiledSnapshotPublished : compiledSnapshotRejected).incrementAndGet();
                    compiledSnapshotNanos.addAndGet(System.nanoTime() - snapshotStartNanos);
                    compiledSnapshotPayloadBytes.addAndGet(snapshot.primitivePayloadBytes());
                }
            } catch (RuntimeException | LinkageError throwable) {
                long failures = compiledSnapshotFailures.incrementAndGet();
                if (failures <= 4L || failures % ERROR_LOG_INTERVAL == 0L) {
                    MCVulkanRT.LOGGER.warn(
                            "compiled RT section snapshot failed: section=({}, {}, {}), failures={}, fallback=renderThreadLevelChunk",
                            sectionPos.x(), sectionPos.y(), sectionPos.z(), failures, throwable
                    );
                }
            }
        } else if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            compiledSnapshotPreflightRejected.incrementAndGet();
            classifyCompiledSnapshotPreflightRejection(key, extractionTicket);
        }
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long layers = 0L;
        long vertices = 0L;
        long indices = 0L;
        long vertexBytes = 0L;
        long indexBytes = 0L;
        String format = "none";
        for (Map.Entry<ChunkSectionLayer, MeshData> entry : results.renderedLayers.entrySet()) {
            MeshData mesh = entry.getValue();
            if (mesh == null) {
                continue;
            }
            MeshData.DrawState draw = mesh.drawState();
            layers++;
            vertices += draw.vertexCount();
            indices += draw.indexCount();
            vertexBytes += mesh.vertexBuffer().remaining();
            java.nio.ByteBuffer indexBuffer = mesh.indexBuffer();
            if (indexBuffer != null) {
                indexBytes += indexBuffer.remaining();
            }
            format = entry.getKey() + ":stride=" + draw.format().getVertexSize()
                    + ",positionOffset=" + draw.format().getElement("Position").offset()
                    + ",topology=" + draw.primitiveTopology()
                    + ",indexType=" + draw.indexType();
        }
        if (layers == 0L) {
            return;
        }
        compiledMeshSections.incrementAndGet();
        compiledMeshLayers.addAndGet(layers);
        compiledMeshVertices.addAndGet(vertices);
        compiledMeshIndices.addAndGet(indices);
        compiledMeshVertexBytes.addAndGet(vertexBytes);
        compiledMeshIndexBytes.addAndGet(indexBytes);
        long now = System.nanoTime();
        long started = COMPILED_MESH_WINDOW_START_NANOS.get();
        if (started == 0L && !COMPILED_MESH_WINDOW_START_NANOS.compareAndSet(0L, now)) {
            started = COMPILED_MESH_WINDOW_START_NANOS.get();
        } else if (started == 0L) {
            started = now;
        }
        if (now - started < 1_000_000_000L
                || !COMPILED_MESH_WINDOW_START_NANOS.compareAndSet(started, now)) {
            return;
        }
        MCVulkanRT.LOGGER.info(
                "rt smoke aggregate: T={}ms, aggregate=vanillaCompiledMesh, windowMs={}, sections={}, layers={}, vertices={}, indices={}, vertexBytes={}, indexBytes={}, rtSnapshotsProduced={}, rtSnapshotsPublished={}, rtSnapshotsRejected={}, rtSnapshotFailures={}, rtSnapshotMicros={}, rtSnapshotPayloadBytes={}, rtSnapshotInboxPending={}, lastSection=({}, {}, {}), lastFormat={}",
                RtTakeoverTimeline.elapsedMillis(),
                (now - started) / 1_000_000L,
                compiledMeshSections.getAndSet(0L),
                compiledMeshLayers.getAndSet(0L),
                compiledMeshVertices.getAndSet(0L),
                compiledMeshIndices.getAndSet(0L),
                compiledMeshVertexBytes.getAndSet(0L),
                compiledMeshIndexBytes.getAndSet(0L),
                compiledSnapshotProduced.get(),
                compiledSnapshotPublished.get(),
                compiledSnapshotRejected.get(),
                compiledSnapshotFailures.get(),
                compiledSnapshotNanos.get() / 1_000L,
                compiledSnapshotPayloadBytes.get(),
                COMPILED_SECTION_SNAPSHOT_INBOX.pendingSnapshots(),
                sectionPos.x(), sectionPos.y(), sectionPos.z(), format
        );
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
        RendererFrameState frameState = LATEST_FRAME_STATE.get();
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
        Map<SectionKey, Long> pendingMutationGenerations =
                PENDING_SECTION_REFRESHES.snapshotMutationGenerations();
        PackedSectionMembership admissionMembership = immutableSourceDrainTarget(target);
        ASYNC_FALLBACK_SNAPSHOT_PIPELINE.reconcileTarget(admissionMembership);
        if (admissionMembership.isEmpty()) {
            IMMUTABLE_SOURCE_ADMISSION_TARGET.set(Set.of());
            return;
        }
        RendererUpdateLoop.BacklogSnapshot backlog = rendererBacklogSnapshot();
        int admissionSlots = Math.min(
                MAX_VISIBLE_SOURCE_DIRTY_REQUESTS_PER_FRAME,
                ASYNC_FALLBACK_SNAPSHOT_PIPELINE.availableAdmissionSlots()
        );
        if (admissionSlots <= 0 || backlog.isCpuBackpressured()) {
            IMMUTABLE_SOURCE_ADMISSION_TARGET.set(Set.of());
            return;
        }
        Comparator<SectionKey> priority = immutableSourcePriority(frameState);
        List<SectionKey> mutationCandidates = selectHighestPrioritySections(
                pendingMutationGenerations.keySet(),
                priority,
                admissionSlots,
                key -> !ASYNC_FALLBACK_SNAPSHOT_PIPELINE.currentSourceCoversMutation(
                        key,
                        pendingMutationGenerations.getOrDefault(key, 0L)
                )
        );
        LinkedHashSet<SectionKey> admitted = new LinkedHashSet<>(mutationCandidates);
        int remainingAdmissionSlots = admissionSlots - admitted.size();
        /*
         * Source classification and snapshot admission must consume the same immutable authority.
         * The extraction target may represent the complete Minecraft view, while this publication
         * is the bounded successor/lookahead plus explicit mutation lane. Querying the larger set
         * scanned roughly 32K sections every frame and admitted work that could not participate in
         * the current native transaction, starving the camera-local window it was meant to feed.
         */
        Set<SectionKey> missingSources = missingReusableForegroundSections(admissionMembership);
        List<SectionKey> sourceMissingCandidates = selectHighestPrioritySections(
                missingSources,
                priority,
                remainingAdmissionSlots,
                key -> !ASYNC_FALLBACK_SNAPSHOT_PIPELINE.hasCurrentSource(key)
                        && !COMPILED_SECTION_SNAPSHOT_INBOX.hasPendingSnapshot(key)
                        && !admitted.contains(key)
        );
        admitted.addAll(sourceMissingCandidates);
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

    private static CameraFluidMedium cameraFluidMedium(Vec3 cameraPos) {
        if (cameraPos == null) {
            return CameraFluidMedium.air();
        }
        try {
            Minecraft minecraft = Minecraft.getInstance();
            ClientLevel level = minecraft == null ? null : minecraft.level;
            if (level == null) {
                return CameraFluidMedium.air();
            }
            BlockPos cameraBlock = BlockPos.containing(cameraPos.x, cameraPos.y, cameraPos.z);
            FluidState fluidState = level.getFluidState(cameraBlock);
            if (fluidState == null || fluidState.isEmpty()) {
                return CameraFluidMedium.air();
            }
            float fluidHeight = Math.max(fluidState.getHeight(level, cameraBlock), fluidState.getOwnHeight());
            double localCameraY = cameraPos.y - cameraBlock.getY();
            if (!(localCameraY < fluidHeight - 1.0e-4D)) {
                return CameraFluidMedium.air();
            }

            boolean lava = fluidState.is(FluidTags.LAVA);
            boolean water = fluidState.is(FluidTags.WATER);
            int rgb = fluidMediumRgb(level, cameraBlock, fluidState, water, lava);
            int alpha = lava ? 255 : (water ? 175 : 210);
            float amountScale = Math.max(0.25F, Math.min(1.0F, fluidState.getAmount() / 8.0F));
            float density = (lava ? 2.60F : (water ? 0.22F : 0.48F)) * amountScale;
            return CameraFluidMedium.fluid(rgb, alpha, density);
        } catch (RuntimeException | LinkageError ex) {
            return CameraFluidMedium.air();
        }
    }

    private static int fluidMediumRgb(
            ClientLevel level,
            BlockPos pos,
            FluidState fluidState,
            boolean water,
            boolean lava
    ) {
        if (lava) {
            return 0xFF5A14;
        }
        int legacyColor = legacyFluidMapColor(level, pos, fluidState);
        if (legacyColor != -1) {
            return legacyColor;
        }
        if (water) {
            return 0x3F76E4;
        }
        return 0x8EA6A0;
    }

    private static int legacyFluidMapColor(ClientLevel level, BlockPos pos, FluidState fluidState) {
        try {
            BlockState legacyBlock = fluidState.createLegacyBlock();
            if (legacyBlock == null) {
                return -1;
            }
            MapColor mapColor = legacyBlock.getMapColor(level, pos);
            if (mapColor == null || mapColor == MapColor.NONE) {
                return -1;
            }
            return mapColor.col & 0x00FF_FFFF;
        } catch (RuntimeException | LinkageError ex) {
            return -1;
        }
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
        if (state == null
                || state.blockLightTint == null
                || state.skyLightColor == null
                || state.ambientColor == null
                || state.nightVisionColor == null) {
            return;
        }
        long revision = lightmapStates.incrementAndGet();
        VanillaLightmapState lightmapState = new VanillaLightmapState(
                revision,
                state.skyFactor,
                state.blockFactor,
                state.nightVisionEffectIntensity,
                state.darknessEffectScale,
                state.bossOverlayWorldDarkening,
                state.brightness,
                state.blockLightTint.x(),
                state.blockLightTint.y(),
                state.blockLightTint.z(),
                state.skyLightColor.x(),
                state.skyLightColor.y(),
                state.skyLightColor.z(),
                state.ambientColor.x(),
                state.ambientColor.y(),
                state.ambientColor.z(),
                state.nightVisionColor.x(),
                state.nightVisionColor.y(),
                state.nightVisionColor.z()
        );
        invokeFrame("lightmapRenderState", renderer -> renderer.onObservedVanillaLightmapState(lightmapState));
    }

    public static void skyRenderState(SkyRenderState state) {
        if (state == null || state.skybox == null || state.skybox == DimensionType.Skybox.NONE) {
            return;
        }

        MinecraftSkySceneAdapter.DynamicFacts facts = switch (state.skybox) {
            case OVERWORLD -> MinecraftSkySceneAdapter.fromOverworldSky(
                    state.sunAngle,
                    state.moonAngle,
                    state.starAngle,
                    state.moonPhase == null ? 0 : state.moonPhase.index(),
                    state.rainBrightness,
                    state.starBrightness,
                    state.skyColor
            );
            case END -> MinecraftSkySceneAdapter.fromEndSky(
                    state.endFlashIntensity,
                    state.endFlashXAngle,
                    state.endFlashYAngle
            );
            case NONE -> MinecraftSkySceneAdapter.empty();
        };
        for (DynamicRenderScene.CelestialBody body : facts.celestialBodies()) {
            dynamicCelestialBody(body);
        }
        for (DynamicRenderScene.SceneLight light : facts.lights()) {
            dynamicLight(light);
        }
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
        if (cameraState == null) {
            return RendererFrameEnvironment.unknown();
        }

        FogData fogData = cameraState.fogData;
        Vector4fc fogColor = fogData != null && fogData.color != null ? fogData.color : fallbackFogColor;
        if (fogColor != null) {
            DynamicRenderScene.EnvironmentState environmentState =
                    MinecraftEnvironmentSceneAdapter.environmentState(
                            fogColor.x(),
                            fogColor.y(),
                            fogColor.z(),
                            fogColor.w(),
                            fogData == null ? 0.0F : fogData.environmentalStart,
                            fogData == null ? 0.0F : fogData.environmentalEnd,
                            fogData == null ? 0.0F : fogData.renderDistanceStart,
                            fogData == null ? 0.0F : fogData.renderDistanceEnd,
                            fogData == null ? 0.0F : fogData.skyEnd,
                            fogData == null ? 0.0F : fogData.cloudEnd,
                            cloudColor,
                            cloudHeight,
                            cloudRange,
                            cloudStatus == null ? 0 : cloudStatus.ordinal(),
                            gameTime,
                            partialTicks,
                            skyVisible
                    );
            dynamicEnvironmentState(environmentState);
        }

        RendererFrameEnvironment frameEnvironment = new RendererFrameEnvironment(
                gameTime,
                partialTicks,
                fogColor == null ? 0.0F : fogColor.w()
        );

        if (weatherState == null || weatherState.intensity <= 0.0F || weatherState.radius <= 0
                || cameraState.pos == null) {
            return frameEnvironment;
        }
        submitWeatherColumns(
                DynamicRenderScene.WeatherKind.RAIN,
                weatherState.rainColumns,
                weatherState.intensity,
                weatherState.radius,
                cameraState.pos.x,
                cameraState.pos.z
        );
        submitWeatherColumns(
                DynamicRenderScene.WeatherKind.SNOW,
                weatherState.snowColumns,
                weatherState.intensity,
                weatherState.radius,
                cameraState.pos.x,
                cameraState.pos.z
        );
        return frameEnvironment;
    }

    private static void submitWeatherColumns(
            DynamicRenderScene.WeatherKind kind,
            List<WeatherEffectRenderer.ColumnInstance> columns,
            float intensity,
            int radius,
            double cameraX,
            double cameraZ
    ) {
        if (columns == null || columns.isEmpty()) {
            return;
        }
        for (WeatherEffectRenderer.ColumnInstance column : columns) {
            if (column == null) {
                continue;
            }
            DynamicRenderScene.WeatherColumn fact = MinecraftEnvironmentSceneAdapter.weatherColumn(
                    kind,
                    column.x(),
                    column.z(),
                    column.bottomY(),
                    column.topY(),
                    column.uOffset(),
                    column.vOffset(),
                    column.lightCoords(),
                    intensity,
                    radius,
                    cameraX,
                    cameraZ
            );
            if (fact.alpha() > 1.0F / 255.0F) {
                dynamicWeatherColumn(fact);
            }
        }
    }

    public static void dynamicScene(DynamicRenderScene dynamicScene) {
        if (dynamicScene == null) {
            return;
        }
        invokeScene("dynamicScene", renderer -> renderer.onObservedDynamicScene(dynamicScene));
    }

    public static void dynamicFrameCollectionStart() {
        invokeScene("dynamicFrameCollectionStart",
                RendererSceneObservationPort::onObservedDynamicFrameCollectionStart);
    }

    public static void dynamicFrameCollectionEnd() {
        invokeScene("dynamicFrameCollectionEnd",
                RendererSceneObservationPort::onObservedDynamicFrameCollectionEnd);
    }

    public static void dynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive) {
        if (primitive == null) {
            return;
        }
        invokeScene("dynamicPrimitive", renderer -> renderer.onObservedDynamicPrimitive(primitive));
    }

    public static void dynamicModelInstance(DynamicRenderScene.DynamicModelInstance instance) {
        if (instance == null) {
            return;
        }
        invokeScene("dynamicModelInstance", renderer -> renderer.onObservedDynamicModelInstance(instance));
    }

    public static void dynamicParticle(DynamicRenderScene.BillboardParticle particle) {
        if (particle == null) {
            return;
        }
        invokeScene("dynamicParticle", renderer -> renderer.onObservedDynamicParticle(particle));
    }

    public static void dynamicBeam(DynamicRenderScene.Beam beam) {
        if (beam == null) {
            return;
        }
        invokeScene("dynamicBeam", renderer -> renderer.onObservedDynamicBeam(beam));
    }

    public static void dynamicBlockDecal(DynamicRenderScene.BlockDecal decal) {
        if (decal == null) {
            return;
        }
        invokeScene("dynamicBlockDecal", renderer -> renderer.onObservedDynamicBlockDecal(decal));
    }

    public static void dynamicWeatherColumn(DynamicRenderScene.WeatherColumn column) {
        if (column == null) {
            return;
        }
        invokeScene("dynamicWeatherColumn", renderer -> renderer.onObservedDynamicWeatherColumn(column));
    }

    public static void dynamicCelestialBody(DynamicRenderScene.CelestialBody body) {
        if (body == null) {
            return;
        }
        invokeScene("dynamicCelestialBody", renderer -> renderer.onObservedDynamicCelestialBody(body));
    }

    public static void dynamicLight(DynamicRenderScene.SceneLight light) {
        if (light == null) {
            return;
        }
        invokeScene("dynamicLight", renderer -> renderer.onObservedDynamicLight(light));
    }

    public static void dynamicEnvironmentState(DynamicRenderScene.EnvironmentState state) {
        if (state == null) {
            return;
        }
        invokeScene("dynamicEnvironmentState", renderer -> renderer.onObservedDynamicEnvironmentState(state));
    }

    public static void clearDynamicScene() {
        invokeScene("clearDynamicScene", RendererSceneObservationPort::onObservedDynamicSceneClear);
    }

    public static boolean tryReplaceLevelRender(RenderTarget mainRenderTarget) {
        long start = System.nanoTime();
        try {
            publishBridgeFrame(TAKEOVER_BRIDGE_TELEMETRY.snapshot());
            return MCVulkanRT.presentation().tryReplaceLevelRender(mainRenderTarget);
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook=levelRendererReplacement, failures={}", count, throwable);
            }
            return false;
        } finally {
            TAKEOVER_BRIDGE_TELEMETRY.recordReplacement(System.nanoTime() - start);
        }
    }

    /**
     * Presents a committed RT frame before vanilla's world frame graph runs.
     * Returning true authorizes the RT-owned tail policy: preserve section
     * compilation and occlusion state advancement, while skipping feature
     * preparation, raster terrain upload and the duplicate world frame graph.
     */
    public static boolean tryReplaceLevelRenderBeforeVanillaWorldFrameGraph(RenderTarget mainRenderTarget) {
        if (!renderReplacementOwnsWorldTail()) {
            return false;
        }
        boolean presented;
        try {
            publishBridgeFrame(TAKEOVER_BRIDGE_TELEMETRY.snapshot());
            presented = MCVulkanRT.presentation().tryReplaceLevelRender(mainRenderTarget);
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn(
                        "RT replacement bridge failed after takeover; retaining RT ownership, failures={}",
                        count,
                        throwable
                );
            }
            presented = MCVulkanRT.presentation().retainRtOwnershipAfterBridgeFailure(
                    mainRenderTarget,
                    throwable.getClass().getSimpleName()
            );
        }
        if (presented) {
            RT_OWNED_WORLD_FRAME_GRAPH.set(true);
        }
        return presented;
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
        boolean owned = RT_OWNED_WORLD_FRAME_GRAPH.get();
        RT_OWNED_WORLD_FRAME_GRAPH.set(false);
        return owned;
    }

    /** Snapshot of the bridge work associated with the current Minecraft outer frame. */
    public static RtTakeoverBridgeTelemetry.Snapshot takeoverBridgeTelemetrySnapshot() {
        return TAKEOVER_BRIDGE_TELEMETRY.snapshot();
    }

    /** Completed bridge work for the outer Minecraft frame that just ended. */
    public static RtTakeoverBridgeTelemetry.Snapshot completedTakeoverBridgeTelemetrySnapshot() {
        return COMPLETED_TAKEOVER_BRIDGE_FRAME.get();
    }

    public static boolean renderReplacementOwnsWorldTail() {
        try {
            return MCVulkanRT.rendererQueries().renderReplacementOwnsWorldTail();
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook=worldTailOwnership, failures={}", count, throwable);
            }
            return false;
        }
    }

    public static boolean capturesDynamicWorldFacts() {
        try {
            return MCVulkanRT.rendererQueries().capturesDynamicWorldFacts();
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook=dynamicWorldCapture, failures={}", count, throwable);
            }
            return false;
        }
    }

    public static boolean dynamicEntityTerrainReady(int chunkX, int chunkZ, boolean vanillaReady) {
        if (vanillaReady) {
            return true;
        }
        try {
            return MCVulkanRT.rendererQueries().hasCommittedTerrainChunk(chunkX, chunkZ);
        } catch (RuntimeException | LinkageError throwable) {
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
                MCVulkanRT.LOGGER.warn("observation hook failed: hook=dynamicTerrainCoverage, failures={}", count, throwable);
            }
            return false;
        }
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
        lightRefreshesCoveredByPendingChunkSnapshots.incrementAndGet();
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
        RendererFrameState frameState = LATEST_FRAME_STATE.get();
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
            TAKEOVER_BRIDGE_TELEMETRY.recordForegroundChunkFlush(0L, before, before);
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
        RendererFrameState frameState = LATEST_FRAME_STATE.get();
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
            smokeForegroundSelectionNanos += System.nanoTime() - selectionStartNanos;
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
        TAKEOVER_BRIDGE_TELEMETRY.recordForegroundChunkFlush(
                System.nanoTime() - start,
                before,
                PENDING_CHUNK_REPLACEMENTS.pendingChunks()
        );
        recordSmokeForegroundChunkFlush(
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
            smokeForegroundChunkIndexLookups += pendingChunks.size();
        }
        boolean bootstrapPending = renderReplacementBootstrapPending();
        for (PendingChunk<LevelChunk> pending : pendingChunks) {
            recordSmokePendingChunkSource(pending.sourceFlags());
            Set<SectionKey> requestedForChunk = targetSectionsByChunk.getOrDefault(pending.key(), Set.of());
            if (!requestedForChunk.isEmpty()) {
                if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                    smokeForegroundRequestedSections += requestedForChunk.size();
                }
                ForegroundReuseCoverage reuseCoverage = foregroundReuseCoverage(requestedForChunk);
                if (!pending.requiresSourceRefresh() && reuseCoverage.reusable()) {
                    recordSmokeForegroundResidentReuse(requestedForChunk.size());
                    RtForegroundAdmissionFlightRecorder.recordChunk(
                            pending.key(),
                            "foregroundSectionReuse",
                            "requestedSections=" + requestedForChunk.size()
                                    + ", coverage=" + reuseCoverage
                    );
                    continue;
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
                     * Dropping this one-shot ticket is safe because the source
                     * request remains attached to the section target, while a
                     * real packet mutation remains represented by Minecraft's
                     * dirty-section lifecycle rather than by this queue.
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
                        smokeForegroundYieldedToLevelExtractor++;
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
                        smokeForegroundSupersededVisibilityTickets++;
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
                smokeForegroundPublishNanos += System.nanoTime() - publishStartNanos;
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

    /**
     * Aggregates the renderer-owned extraction transaction once per smoke
     * second.  This intentionally reports the budget decision and extracted
     * payload separately: a queued chunk is not evidence that its sections
     * reached the scene database.
     */
    private static void recordSmokeForegroundChunkFlush(
            long startedNanos,
            int pendingBefore,
            int drainedChunks,
            int maxChunks,
            int targetSections,
            boolean deadlineReached,
            boolean countBudgetReached,
            int pendingAfter
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        if (smokeForegroundWindowStartNanos == 0L) {
            smokeForegroundWindowStartNanos = now;
        }
        smokeForegroundFlushes++;
        smokeForegroundPendingAtStart += pendingBefore;
        smokeForegroundDrainedChunks += drainedChunks;
        smokeForegroundFlushNanos += now - startedNanos;
        smokeForegroundPendingAfter = pendingAfter;
        if (deadlineReached) {
            smokeForegroundTimeDeferrals++;
        } else if (countBudgetReached && pendingAfter > 0) {
            smokeForegroundCountDeferrals++;
        }
        if (now - smokeForegroundWindowStartNanos < 1_000_000_000L) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "foregroundChunkExtraction",
                "windowMs=" + (now - smokeForegroundWindowStartNanos) / 1_000_000L
                        + ", flushes=" + smokeForegroundFlushes
                        + ", pendingAtStart=" + smokeForegroundPendingAtStart
                        + ", drainedChunks=" + smokeForegroundDrainedChunks
                        + ", requestedSections=" + smokeForegroundRequestedSections
                        + ", extractedChunks=" + smokeForegroundExtractedChunks
                        + ", chunkIndexLookups=" + smokeForegroundChunkIndexLookups
                        + ", fallbackSections=" + smokeForegroundFallbackSections
                        + ", fallbackResidentSource={hits=" + smokeForegroundFallbackResidentSourceHits
                        + ", misses=" + smokeForegroundFallbackResidentSourceMisses + "}"
                        + ", fallbackCause={bootstrap=" + smokeForegroundBootstrapFallbackSections
                        + ", active=" + smokeForegroundActiveFallbackSections
                        + ", contentRefresh=" + smokeForegroundContentRefreshFallbackSections
                        + ", visibility=" + smokeForegroundVisibilityFallbackSections
                        + ", inboxPayload=" + smokeForegroundFallbackInboxPayloadSections + "}"
                        + ", residentReuseSections=" + smokeForegroundResidentReuseSections
                        + ", estimatedBlockVisits=" + smokeForegroundEstimatedBlockVisits
                        + ", extractionMicros=" + smokeForegroundExtractionNanos / 1_000L
                        + ", selectionMicros=" + smokeForegroundSelectionNanos / 1_000L
                        + ", publishMicros=" + smokeForegroundPublishNanos / 1_000L
                        + ", fallbackAfterWorkerReject=" + smokeForegroundPreviouslyWorkerRejectedSections
                        + ", maxWorkerRejectAgeFrames=" + smokeForegroundMaxWorkerRejectionAgeFrames
                        + ", flushMicros=" + smokeForegroundFlushNanos / 1_000L
                        + ", compiledInboxDrainCalls=" + smokeCompiledInboxDrainCalls
                        + ", compiledInboxTargetSections=" + smokeCompiledInboxTargetSections
                        + ", compiledInboxHits=" + smokeCompiledInboxHits
                        + ", compiledInboxMisses=" + smokeCompiledInboxMisses
                        + ", compiledInboxStalePending=" + smokeCompiledInboxStalePending
                        + ", compiledInboxPending=" + smokeCompiledInboxPending
                        /* Atomically exchange worker counters so this line is one exact smoke-second ledger. */
                        + ", workerSnapshotsProduced=" + compiledSnapshotProduced.getAndSet(0L)
                        + ", workerSnapshotsPublished=" + compiledSnapshotPublished.getAndSet(0L)
                        + ", workerSnapshotsPreflightRejected=" + compiledSnapshotPreflightRejected.getAndSet(0L)
                        + ", workerPreflightReasons={emptyTicket="
                        + compiledSnapshotRejectedEmptyTicket.getAndSet(0L)
                        + ", visible=" + compiledSnapshotRejectedVisible.getAndSet(0L)
                        + ", resident=" + compiledSnapshotRejectedResident.getAndSet(0L)
                        + ", outsideRtRange=" + compiledSnapshotRejectedOutsideRtRange.getAndSet(0L)
                        + ", maxChunkChebyshev=" + compiledSnapshotRejectedMaxChebyshevDistance.getAndSet(0L)
                        + "}"
                        + ", workerSnapshotsRejected=" + compiledSnapshotRejected.getAndSet(0L)
                        + ", workerSnapshotTicketChanges=" + compiledSnapshotGenerationChanged.getAndSet(0L)
                        + ", workerSnapshotFailures=" + compiledSnapshotFailures.getAndSet(0L)
                        + ", workerSnapshotMicros=" + compiledSnapshotNanos.getAndSet(0L) / 1_000L
                        + ", workerSnapshotPayloadBytes=" + compiledSnapshotPayloadBytes.getAndSet(0L)
                        + ", activeFallbackToCompiled={awaited="
                        + activeFallbackAwaitingCompiledSource.getAndSet(0L)
                        + ", matched=" + activeFallbackCompiledSourceMatched.getAndSet(0L)
                        + ", latencyMicros=" + activeFallbackCompiledSourceLatencyNanos.getAndSet(0L) / 1_000L
                        + ", maxLatencyMicros=" + activeFallbackCompiledSourceMaxLatencyNanos.getAndSet(0L) / 1_000L
                        + ", stillAwaiting=" + ACTIVE_FALLBACK_AWAITING_COMPILED_SOURCE.size() + "}"
                        + ", " + ASYNC_FALLBACK_SNAPSHOT_PIPELINE.exchangeTelemetry()
                        + ", packetGenerations={ingress=" + smokePacketIngresses.getAndSet(0L)
                        + ", foregroundFresh=" + smokeForegroundFreshPacketAdmissions.getAndSet(0L)
                        + ", foregroundDuplicate=" + smokeForegroundDuplicatePacketAdmissions.getAndSet(0L)
                        + ", foregroundMissing=" + smokeForegroundMissingPacketAdmissions.getAndSet(0L) + "}"
                        + ", admissionDecision={chunks=" + smokeAdmissionDecisions.getAndSet(0L)
                        + ", requestedSections=" + smokeAdmissionRequestedSections.getAndSet(0L)
                        + ", emptyTickets=" + smokeAdmissionEmptyTickets.getAndSet(0L)
                        + ", contentChanged=" + smokeAdmissionContentChanged.getAndSet(0L)
                        + ", alreadySnapshotted=" + smokeAdmissionAlreadySnapshotted.getAndSet(0L)
                        + ", foregroundPending=" + smokeAdmissionForegroundPending.getAndSet(0L)
                        + ", residentPending=" + smokeAdmissionResidentPending.getAndSet(0L)
                        + ", coverage={source=" + smokeAdmissionResidentSourceCoverage.getAndSet(0L)
                        + ", output=" + smokeAdmissionRetainedOutputCoverage.getAndSet(0L)
                        + ", none=" + smokeAdmissionNoCoverage.getAndSet(0L) + "}"
                        + ", result={enqueueContent=" + smokeAdmissionEnqueuedContent.getAndSet(0L)
                        + ", enqueueFirst=" + smokeAdmissionEnqueuedFirst.getAndSet(0L)
                        + ", enqueueCoverageMissing=" + smokeAdmissionEnqueuedCoverageMissing.getAndSet(0L)
                        + ", reuse=" + smokeAdmissionSkippedCoverageReuse.getAndSet(0L)
                        + ", pending=" + smokeAdmissionSkippedPending.getAndSet(0L) + "}}"
                        + ", admissions=" + smokeForegroundAdmissionDelta()
                        + ", timeDeferrals=" + smokeForegroundTimeDeferrals
                        + ", countDeferrals=" + smokeForegroundCountDeferrals
                        + ", yieldedToLevelExtractor=" + smokeForegroundYieldedToLevelExtractor
                        + ", supersededVisibilityTickets=" + smokeForegroundSupersededVisibilityTickets
                        + ", pendingAfter=" + smokeForegroundPendingAfter
                        + ", pendingSources=" + smokeForegroundPendingSourcesAsLogFragment()
                        + ", lastMaxChunks=" + maxChunks
                        + ", lastTargetSections=" + targetSections
        );
        smokeForegroundWindowStartNanos = now;
        smokeForegroundFlushes = 0L;
        smokeForegroundPendingAtStart = 0L;
        smokeForegroundDrainedChunks = 0L;
        smokeForegroundRequestedSections = 0L;
        smokeForegroundExtractedChunks = 0L;
        smokeForegroundChunkIndexLookups = 0L;
        smokeForegroundFallbackSections = 0L;
        smokeForegroundFallbackResidentSourceHits = 0L;
        smokeForegroundFallbackResidentSourceMisses = 0L;
        smokeForegroundBootstrapFallbackSections = 0L;
        smokeForegroundActiveFallbackSections = 0L;
        smokeForegroundContentRefreshFallbackSections = 0L;
        smokeForegroundVisibilityFallbackSections = 0L;
        smokeForegroundFallbackInboxPayloadSections = 0L;
        smokeForegroundResidentReuseSections = 0L;
        smokeForegroundEstimatedBlockVisits = 0L;
        smokeCompiledInboxDrainCalls = 0L;
        smokeCompiledInboxTargetSections = 0L;
        smokeCompiledInboxHits = 0L;
        smokeCompiledInboxMisses = 0L;
        smokeCompiledInboxStalePending = 0;
        smokeCompiledInboxPending = 0;
        smokeForegroundExtractionNanos = 0L;
        smokeForegroundSelectionNanos = 0L;
        smokeForegroundPublishNanos = 0L;
        smokeForegroundPreviouslyWorkerRejectedSections = 0L;
        smokeForegroundMaxWorkerRejectionAgeFrames = 0L;
        smokeForegroundFlushNanos = 0L;
        smokeForegroundPendingPacketSources = 0L;
        smokeForegroundPendingFrustumSources = 0L;
        smokeForegroundPendingDeferredSources = 0L;
        smokeForegroundPendingUnknownSources = 0L;
        smokeForegroundTimeDeferrals = 0L;
        smokeForegroundCountDeferrals = 0L;
        smokeForegroundYieldedToLevelExtractor = 0L;
        smokeForegroundSupersededVisibilityTickets = 0L;
    }

    private static void recordSmokeForegroundExtraction(int requestedSections, long extractionNanos) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        smokeForegroundRequestedSections += requestedSections;
        smokeForegroundExtractedChunks++;
        smokeForegroundFallbackSections += requestedSections;
        smokeForegroundEstimatedBlockVisits +=
                (long) requestedSections * SectionVoxelSnapshot.BLOCKS_PER_SECTION;
        smokeForegroundExtractionNanos += extractionNanos;
    }

    private static void recordSmokePendingChunkSource(int sourceFlags) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        if ((sourceFlags & PENDING_CHUNK_SOURCE_PACKET) != 0) {
            smokeForegroundPendingPacketSources++;
        }
        if ((sourceFlags & PENDING_CHUNK_SOURCE_FRUSTUM_DISCOVERY) != 0) {
            smokeForegroundPendingFrustumSources++;
        }
        if ((sourceFlags & PENDING_CHUNK_SOURCE_DEFERRED_PACKET) != 0) {
            smokeForegroundPendingDeferredSources++;
        }
        if ((sourceFlags & PENDING_CHUNK_SOURCE_UNKNOWN) != 0) {
            smokeForegroundPendingUnknownSources++;
        }
    }

    private static String smokeForegroundPendingSourcesAsLogFragment() {
        return "{packet=" + smokeForegroundPendingPacketSources
                + ",frustum=" + smokeForegroundPendingFrustumSources
                + ",deferred=" + smokeForegroundPendingDeferredSources
                + ",unknown=" + smokeForegroundPendingUnknownSources + "}";
    }

    private static void recordSmokeForegroundAdmissionDecision(
            int requestedSections,
            ForegroundReuseCoverage coverage,
            boolean contentChanged,
            boolean alreadySnapshotted,
            boolean foregroundPending,
            boolean residentPending
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        smokeAdmissionDecisions.incrementAndGet();
        smokeAdmissionRequestedSections.addAndGet(requestedSections);
        if (requestedSections == 0) {
            smokeAdmissionEmptyTickets.incrementAndGet();
        }
        if (contentChanged) {
            smokeAdmissionContentChanged.incrementAndGet();
        }
        if (alreadySnapshotted) {
            smokeAdmissionAlreadySnapshotted.incrementAndGet();
        }
        if (foregroundPending) {
            smokeAdmissionForegroundPending.incrementAndGet();
        }
        if (residentPending) {
            smokeAdmissionResidentPending.incrementAndGet();
        }
        switch (coverage) {
            case RESIDENT_SOURCE -> smokeAdmissionResidentSourceCoverage.incrementAndGet();
            case RETAINED_RENDERER_OUTPUT -> smokeAdmissionRetainedOutputCoverage.incrementAndGet();
            case NONE -> smokeAdmissionNoCoverage.incrementAndGet();
        }
    }

    private static void recordSmokeForegroundAdmissionResult(
            boolean enqueued,
            boolean contentChanged,
            boolean alreadySnapshotted,
            ForegroundReuseCoverage coverage,
            boolean pending
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        if (enqueued) {
            if (contentChanged) {
                smokeAdmissionEnqueuedContent.incrementAndGet();
            } else if (!alreadySnapshotted) {
                smokeAdmissionEnqueuedFirst.incrementAndGet();
            } else if (!coverage.reusable()) {
                smokeAdmissionEnqueuedCoverageMissing.incrementAndGet();
            }
            return;
        }
        if (pending) {
            smokeAdmissionSkippedPending.incrementAndGet();
        } else if (coverage.reusable()) {
            smokeAdmissionSkippedCoverageReuse.incrementAndGet();
        }
    }

    private static void recordSmokeForegroundResidentReuse(int sections) {
        if (RtTakeoverTimeline.edgeLoggingEnabled()) {
            smokeForegroundResidentReuseSections += sections;
        }
    }

    /** Records only bounded smoke causality dimensions for a synchronous voxel fallback. */
    private static void recordSmokeForegroundFallbackCause(
            boolean bootstrapPending,
            boolean requiresSourceRefresh,
            boolean inboxPayloadExists
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        if (bootstrapPending) {
            smokeForegroundBootstrapFallbackSections++;
        } else {
            smokeForegroundActiveFallbackSections++;
        }
        if (requiresSourceRefresh) {
            smokeForegroundContentRefreshFallbackSections++;
        } else {
            smokeForegroundVisibilityFallbackSections++;
        }
        if (inboxPayloadExists) {
            smokeForegroundFallbackInboxPayloadSections++;
        }
    }

    private static void recordActiveFallbackAwaitingCompiledSource(
            SectionKey key,
            boolean bootstrapPending,
            boolean inboxPayloadExists
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled() || bootstrapPending || inboxPayloadExists) {
            return;
        }
        if (ACTIVE_FALLBACK_AWAITING_COMPILED_SOURCE.size()
                >= MAX_ACTIVE_FALLBACK_AWAITING_COMPILED_SOURCES) {
            return;
        }
        if (ACTIVE_FALLBACK_AWAITING_COMPILED_SOURCE.putIfAbsent(key, System.nanoTime()) == null) {
            activeFallbackAwaitingCompiledSource.incrementAndGet();
        }
    }

    private static void recordActiveFallbackCompiledSourceArrival(SectionKey key) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        Long fallbackStartNanos = ACTIVE_FALLBACK_AWAITING_COMPILED_SOURCE.remove(key);
        if (fallbackStartNanos == null) {
            return;
        }
        long latencyNanos = Math.max(0L, System.nanoTime() - fallbackStartNanos);
        activeFallbackCompiledSourceMatched.incrementAndGet();
        activeFallbackCompiledSourceLatencyNanos.addAndGet(latencyNanos);
        activeFallbackCompiledSourceMaxLatencyNanos.accumulateAndGet(latencyNanos, Math::max);
    }

    /**
     * Proves whether Minecraft's worker-produced section path actually supplies
     * immutable RT payloads before the render thread falls back to voxel
     * extraction. Counts are aggregated with the foreground transaction so the
     * diagnostic path never emits per-section log traffic.
     */
    private static void recordSmokeCompiledInboxDrain(
            int targetSections,
            int hits,
            int stalePending,
            int pendingAfter
    ) {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        smokeCompiledInboxDrainCalls++;
        smokeCompiledInboxTargetSections += targetSections;
        smokeCompiledInboxHits += hits;
        smokeCompiledInboxMisses += Math.max(0, targetSections - hits);
        smokeCompiledInboxStalePending = Math.max(smokeCompiledInboxStalePending, stalePending);
        smokeCompiledInboxPending = pendingAfter;
    }

    private static void flushPendingResidentChunkReplacements(boolean bootstrapIngestionActive) {
        long start = System.nanoTime();
        int before = PENDING_RESIDENT_CHUNK_REPLACEMENTS.pendingChunks();
        if (!PENDING_RESIDENT_CHUNK_REPLACEMENTS.hasPending()) {
            TAKEOVER_BRIDGE_TELEMETRY.recordResidentChunkFlush(0L, before, before);
            return;
        }
        RendererUpdateLoop.BacklogSnapshot backlog = rendererBacklogSnapshot();
        int maxChunks = chunkSnapshotBudgetThisFrame(backlog, bootstrapIngestionActive);
        long deadlineNanos = flushDeadlineNanos(
                bootstrapIngestionActive
                        ? DEFAULT_LOADING_MAX_CHUNK_FLUSH_MICROS_PER_FRAME
                        : maxChunkFlushMicrosPerFrame()
        );
        RendererFrameState frameState = LATEST_FRAME_STATE.get();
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
        TAKEOVER_BRIDGE_TELEMETRY.recordResidentChunkFlush(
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            TAKEOVER_BRIDGE_TELEMETRY.recordSectionRefreshFlush(0L, before, before);
            return;
        }
        int maxSections = dirtySectionRefreshBudgetThisFrame(rendererBacklogSnapshot());
        RendererFrameState frameState = LATEST_FRAME_STATE.get();
        for (PendingSectionRefresh<LevelChunk> refresh : PENDING_SECTION_REFRESHES.peek(maxSections, frameState)) {
            flushPendingSectionRefresh(refresh);
        }
        TAKEOVER_BRIDGE_TELEMETRY.recordSectionRefreshFlush(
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
                long count = hookErrors.incrementAndGet();
                if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
        LinkedHashSet<SectionKey> sectionsRequiringAdmission = new LinkedHashSet<>();
        for (SectionKey key : nextGeneration) {
            if (!previousGeneration.contains(key)
                    || !foregroundReuseCoverage(Set.of(key)).reusable()) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            compiledSnapshotRejectedEmptyTicket.incrementAndGet();
            return;
        }
        if (VISIBLE_SECTION_TARGET.get().keys().contains(key)) {
            compiledSnapshotRejectedVisible.incrementAndGet();
            if (smokeRejectedVisibleFrameSequences.size() < MAX_SMOKE_REJECTED_VISIBLE_KEYS) {
                smokeRejectedVisibleFrameSequences.put(key, Math.max(0L, LATEST_FRAME_STATE.get().sequence()));
            }
            return;
        }
        if (TERRAIN_RESIDENCY.snapshot().residentChunks().contains(key.chunkKey())) {
            compiledSnapshotRejectedResident.incrementAndGet();
        } else {
            compiledSnapshotRejectedOutsideRtRange.incrementAndGet();
        }
        RendererFrameState frameState = LATEST_FRAME_STATE.get();
        if (frameState.valid()) {
            int cameraChunkX = blockToSectionCoord(frameState.cameraX());
            int cameraChunkZ = blockToSectionCoord(frameState.cameraZ());
            long distance = Math.max(
                    Math.abs((long) key.x() - cameraChunkX),
                    Math.abs((long) key.z() - cameraChunkZ)
            );
            compiledSnapshotRejectedMaxChebyshevDistance.accumulateAndGet(distance, Math::max);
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
    static final class ExtractionTarget {
        private static final ExtractionTarget EMPTY = new ExtractionTarget(
                PackedSectionMembership.empty(), PackedSectionMembership.empty()
        );

        private final Set<SectionKey> keys;
        private final PackedSectionMembership membership;

        private ExtractionTarget(
                Set<SectionKey> trustedFrozenKeys,
                PackedSectionMembership membership
        ) {
            this.keys = trustedFrozenKeys;
            this.membership = membership;
        }

        Set<SectionKey> keys() {
            return keys;
        }

        PackedSectionMembership membership() {
            return membership;
        }

        Map<ChunkKey, Set<SectionKey>> sectionsByChunk() {
            return membership.sectionsByChunk();
        }

        static ExtractionTarget empty() {
            return EMPTY;
        }

        static ExtractionTarget from(Set<SectionKey> keys) {
            return from(keys, EMPTY);
        }

        static ExtractionTarget from(Set<SectionKey> keys, ExtractionTarget reusableColumns) {
            Objects.requireNonNull(keys, "keys");
            Objects.requireNonNull(reusableColumns, "reusableColumns");
            if (keys.isEmpty()) {
                return EMPTY;
            }
            PackedSectionMembership frozen = PackedSectionMembership.copyOf(
                    keys, reusableColumns.membership
            );
            return reusableColumns.membership.equals(frozen)
                    ? reusableColumns.withKeysIdentity(frozen)
                    : new ExtractionTarget(frozen, frozen);
        }

        static ExtractionTarget fromMembership(
                PackedSectionMembership membership,
                ExtractionTarget reusableColumns
        ) {
            Objects.requireNonNull(membership, "membership");
            Objects.requireNonNull(reusableColumns, "reusableColumns");
            if (membership.isEmpty()) {
                return EMPTY;
            }
            if (reusableColumns.membership.equals(membership)) {
                return reusableColumns.keys == membership
                        ? reusableColumns
                        : new ExtractionTarget(membership, reusableColumns.membership);
            }
            return new ExtractionTarget(membership, membership);
        }

        /**
         * Publishes a key set already frozen at the authoritative frustum
         * boundary.  It deliberately takes ownership without copying because
         * the only caller is this class's {@code Set.copyOf} publication path.
         */
        static ExtractionTarget fromFrozenKeys(Set<SectionKey> frozenKeys, ExtractionTarget reusableColumns) {
            Objects.requireNonNull(frozenKeys, "frozenKeys");
            Objects.requireNonNull(reusableColumns, "reusableColumns");
            if (frozenKeys.isEmpty()) {
                return EMPTY;
            }
            if (reusableColumns.keys.equals(frozenKeys)) {
                return reusableColumns;
            }
            PackedSectionMembership membership = PackedSectionMembership.copyOf(
                    frozenKeys, reusableColumns.membership
            );
            return new ExtractionTarget(frozenKeys, membership);
        }

        ExtractionTarget withKeysIdentity(Set<SectionKey> equalFrozenKeys) {
            Objects.requireNonNull(equalFrozenKeys, "equalFrozenKeys");
            if (keys == equalFrozenKeys) {
                return this;
            }
            if (!keys.equals(equalFrozenKeys)) {
                throw new IllegalArgumentException("extraction target key membership must remain unchanged");
            }
            return new ExtractionTarget(equalFrozenKeys, membership);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof ExtractionTarget target)) {
                return false;
            }
            return keys.equals(target.keys);
        }

        @Override
        public int hashCode() {
            return keys.hashCode();
        }
    }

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
        recordSmokeForegroundAdmissionDecision(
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
            foregroundResidentPromotions.incrementAndGet();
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
            recordSmokeForegroundAdmissionResult(
                    false,
                    effectiveContentChanged,
                    alreadySnapshotted,
                    reuseCoverage,
                    foregroundPending || residentPending
            );
            if (alreadySnapshotted && sourceStillResident) {
                foregroundSourceReuses.incrementAndGet();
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
        recordSmokeForegroundAdmissionResult(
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
            foregroundContentAdmissions.incrementAndGet();
        } else if (alreadySnapshotted) {
            foregroundReextractAfterEviction.incrementAndGet();
        } else {
            foregroundFirstAdmissions.incrementAndGet();
        }
    }

    private static String smokeForegroundAdmissionDelta() {
        long first = foregroundFirstAdmissions.get();
        long content = foregroundContentAdmissions.get();
        long afterEviction = foregroundReextractAfterEviction.get();
        long reuse = foregroundSourceReuses.get();
        long residentPromotion = foregroundResidentPromotions.get();
        String delta = "{first=" + Math.max(0L, first - smokeLastForegroundFirstAdmissions)
                + ", content=" + Math.max(0L, content - smokeLastForegroundContentAdmissions)
                + ", afterEviction=" + Math.max(0L, afterEviction - smokeLastForegroundReextractAfterEviction)
                + ", reuse=" + Math.max(0L, reuse - smokeLastForegroundSourceReuses)
                + ", residentPromotion="
                + Math.max(0L, residentPromotion - smokeLastForegroundResidentPromotions) + "}";
        smokeLastForegroundFirstAdmissions = first;
        smokeLastForegroundContentAdmissions = content;
        smokeLastForegroundReextractAfterEviction = afterEviction;
        smokeLastForegroundSourceReuses = reuse;
        smokeLastForegroundResidentPromotions = residentPromotion;
        return delta;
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
                long count = hookErrors.incrementAndGet();
                if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
                foregroundFirstAdmissions.get(),
                foregroundContentAdmissions.get(),
                foregroundReextractAfterEviction.get(),
                foregroundSourceReuses.get(),
                bootstrapPinClears.get(),
                lightRefreshesCoveredByPendingChunkSnapshots.get()
        );
    }

    /**
     * Transfers coherent, immutable evidence at an outer-frame boundary. The
     * hook retains queue ownership; the renderer only receives values for
     * diagnostics, so neither side can mutate the other's lifecycle state.
     */
    private static void publishBridgeFrame(RtTakeoverBridgeTelemetry.Snapshot telemetry) {
        BridgeOwnershipSnapshot ownership = bridgeOwnershipSnapshot();
        ResidentWindowSnapshot residentWindow = ownership.residentWindow();
        RtTakeoverBridgeTelemetry.OwnershipSnapshot rendererOwnership =
                new RtTakeoverBridgeTelemetry.OwnershipSnapshot(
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
        invokeFrame(
                "bridgeFramePublication",
                observation -> observation.onObservedBridgeFrame(
                        new RtTakeoverBridgeTelemetry.Publication(telemetry, rendererOwnership)
                )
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
            smokePacketIngresses.incrementAndGet();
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
        switch (kind) {
            case FRESH -> smokeForegroundFreshPacketAdmissions.incrementAndGet();
            case DUPLICATE -> smokeForegroundDuplicatePacketAdmissions.incrementAndGet();
            case MISSING -> smokeForegroundMissingPacketAdmissions.incrementAndGet();
        }
    }

    static PacketAdmissionKind classifyPacketAdmission(Long generation, Long previouslyAdmittedGeneration) {
        if (generation == null) {
            return PacketAdmissionKind.MISSING;
        }
        return previouslyAdmittedGeneration == null || generation.longValue() > previouslyAdmittedGeneration.longValue()
                ? PacketAdmissionKind.FRESH
                : PacketAdmissionKind.DUPLICATE;
    }

    enum PacketAdmissionKind {
        FRESH,
        DUPLICATE,
        MISSING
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            long count = hookErrors.incrementAndGet();
            if (count <= 4 || count % ERROR_LOG_INTERVAL == 0) {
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
            if (orientation == null) {
                return null;
            }

            Vector3f forward = new Vector3f(MC_FORWARD).rotate(orientation);
            Vector3f right = new Vector3f(MC_LEFT).rotate(orientation).negate();
            Vector3f up = new Vector3f(MC_UP).rotate(orientation);
            if (!normalize(forward) || !normalize(right) || !normalize(up)) {
                return null;
            }
            return new CameraBasis(forward, right, up);
        }

        private static boolean normalize(Vector3f vector) {
            float lengthSquared = vector.lengthSquared();
            if (!Float.isFinite(lengthSquared) || lengthSquared < 1.0e-12F) {
                return false;
            }
            vector.mul(FastInverseSqrt.inverseSqrt(lengthSquared));
            return Float.isFinite(vector.x()) && Float.isFinite(vector.y()) && Float.isFinite(vector.z());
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

    /**
     * Persistent dirty-key storage with a cheap producer path.
     *
     * <p>ConcurrentHashMap's key set provides atomic add/remove and a weakly
     * consistent iterator. That is the required contract here: packet and
     * worker producers never block on a whole-set copy, while the relatively
     * rare ownership report receives its own immutable point-in-time value.</p>
     */
    static final class ChunkKeyIndex {
        private final Set<ChunkKey> keys = ConcurrentHashMap.newKeySet();

        boolean add(ChunkKey key) {
            return keys.add(Objects.requireNonNull(key, "key"));
        }

        boolean remove(ChunkKey key) {
            return keys.remove(Objects.requireNonNull(key, "key"));
        }

        boolean contains(ChunkKey key) {
            return keys.contains(Objects.requireNonNull(key, "key"));
        }

        void clear() {
            keys.clear();
        }

        int size() {
            return keys.size();
        }

        Set<ChunkKey> snapshot() {
            return Set.copyOf(keys);
        }
    }

    static final class PendingChunkReplacements<T> {
        private final Long2ObjectLinkedOpenHashMap<PendingChunk<T>> pendingChunks =
                new Long2ObjectLinkedOpenHashMap<>();
        private Set<ChunkKey> cachedKeySnapshot = Set.of();
        private boolean keySnapshotDirty;
        private long nextPendingSequence = 1L;
        private long cameraPriorityDrainFrames;

        synchronized void enqueue(ChunkKey key, T value, boolean requiresSourceRefresh) {
            enqueue(key, value, requiresSourceRefresh, PENDING_CHUNK_SOURCE_UNKNOWN);
        }

        synchronized void enqueue(ChunkKey key, T value, boolean requiresSourceRefresh, int sourceFlags) {
            if (key == null || value == null) {
                throw new IllegalArgumentException("pending chunk replacement requires key and value");
            }
            if (sourceFlags == 0) {
                throw new IllegalArgumentException("pending chunk replacement requires a source");
            }
            long packedKey = key.packed();
            PendingChunk<T> previous = pendingChunks.get(packedKey);
            long sequence = previous == null ? nextPendingSequence() : previous.sequence();
            pendingChunks.put(
                    packedKey,
                    new PendingChunk<>(
                            key,
                            value,
                            requiresSourceRefresh || (previous != null && previous.requiresSourceRefresh()),
                            sourceFlags | (previous == null ? 0 : previous.sourceFlags()),
                            sequence,
                            previous == null ? System.nanoTime() : previous.queuedNanos()
                    )
            );
            keySnapshotDirty |= previous == null;
        }

        synchronized void discard(ChunkKey key) {
            if (key == null) {
                return;
            }
            if (pendingChunks.remove(key.packed()) != null) {
                keySnapshotDirty = true;
            }
        }

        synchronized List<PendingChunk<T>> drain(int maxChunks, RendererFrameState frameState) {
            if (maxChunks < 0) {
                throw new IllegalArgumentException("maxChunks must not be negative");
            }
            int selectedCount = Math.min(maxChunks, pendingChunks.size());
            if (selectedCount <= 0) {
                return List.of();
            }

            List<ChunkKey> selectedKeys = selectPendingChunkKeys(selectedCount, frameState);
            List<PendingChunk<T>> selectedChunks = new ArrayList<>(selectedKeys.size());
            for (ChunkKey key : selectedKeys) {
                PendingChunk<T> pending = pendingChunks.remove(key.packed());
                if (pending != null) {
                    selectedChunks.add(pending);
                }
            }
            keySnapshotDirty |= !selectedChunks.isEmpty();
            return selectedChunks;
        }

        synchronized PendingChunk<T> drainOne(RendererFrameState frameState) {
            List<PendingChunk<T>> selected = drain(1, frameState);
            return selected.isEmpty() ? null : selected.get(0);
        }

        synchronized int pendingChunks() {
            return pendingChunks.size();
        }

        synchronized Set<ChunkKey> snapshotKeys() {
            if (keySnapshotDirty) {
                LinkedHashSet<ChunkKey> keys = new LinkedHashSet<>(pendingChunks.size());
                for (PendingChunk<T> pending : pendingChunks.values()) {
                    keys.add(pending.key());
                }
                cachedKeySnapshot = Collections.unmodifiableSet(keys);
                keySnapshotDirty = false;
            }
            return cachedKeySnapshot;
        }

        synchronized boolean hasPending() {
            return !pendingChunks.isEmpty();
        }

        synchronized boolean contains(int chunkX, int chunkZ) {
            return pendingChunks.containsKey(ChunkKey.pack(chunkX, chunkZ));
        }

        synchronized boolean contains(ChunkKey key) {
            return key != null && contains(key.x(), key.z());
        }

        synchronized void clear() {
            pendingChunks.clear();
            cachedKeySnapshot = Set.of();
            keySnapshotDirty = false;
            nextPendingSequence = 1L;
            cameraPriorityDrainFrames = 0L;
        }

        private List<ChunkKey> selectPendingChunkKeys(int selectedCount, RendererFrameState frameState) {
            RendererFrameState effectiveFrameState = frameState == null ? RendererFrameState.unavailable() : frameState;
            if (!effectiveFrameState.valid() || pendingChunks.size() <= selectedCount) {
                return oldestPendingChunkKeys(selectedCount);
            }

            cameraPriorityDrainFrames++;
            LinkedHashSet<ChunkKey> selected = new LinkedHashSet<>(selectedCount);
            // Keep a small FIFO escape hatch so far terrain eventually catches up while nearby chunks stream first.
            addOldestPendingChunkKeys(selected, fairDrainSlots(selectedCount));

            List<PendingChunk<T>> prioritized = new ArrayList<>(pendingChunks.size());
            for (PendingChunk<T> pending : pendingChunks.values()) {
                if (!selected.contains(pending.key())) {
                    prioritized.add(pending);
                }
            }
            prioritized.sort(cameraPriorityComparator(effectiveFrameState));
            for (PendingChunk<T> pending : prioritized) {
                if (selected.size() >= selectedCount) {
                    break;
                }
                selected.add(pending.key());
            }
            return new ArrayList<>(selected);
        }

        private List<ChunkKey> oldestPendingChunkKeys(int count) {
            LinkedHashSet<ChunkKey> selected = new LinkedHashSet<>(count);
            addOldestPendingChunkKeys(selected, count);
            return new ArrayList<>(selected);
        }

        private void addOldestPendingChunkKeys(Set<ChunkKey> selected, int count) {
            if (count <= 0) {
                return;
            }
            for (PendingChunk<T> pending : pendingChunks.values()) {
                if (selected.size() >= count || selected.size() >= pendingChunks.size()) {
                    return;
                }
                selected.add(pending.key());
            }
        }

        private int fairDrainSlots(int selectedCount) {
            if (cameraPriorityDrainFrames % CHUNK_PRIORITY_FAIR_DRAIN_INTERVAL != 0L) {
                return 0;
            }
            if (selectedCount <= 1) {
                return selectedCount;
            }
            return Math.max(1, selectedCount / CHUNK_PRIORITY_FAIR_QUOTA_DIVISOR);
        }

        private long nextPendingSequence() {
            if (nextPendingSequence == Long.MAX_VALUE) {
                renumberPendingChunks();
            }
            return nextPendingSequence++;
        }

        private void renumberPendingChunks() {
            long sequence = 1L;
            for (var entry : pendingChunks.long2ObjectEntrySet()) {
                PendingChunk<T> pending = entry.getValue();
                entry.setValue(new PendingChunk<>(
                        pending.key(), pending.value(), pending.requiresSourceRefresh(), pending.sourceFlags(), sequence++, pending.queuedNanos()
                ));
            }
            nextPendingSequence = sequence;
        }
    }

    record PendingChunk<T>(
            ChunkKey key,
            T value,
            boolean requiresSourceRefresh,
            int sourceFlags,
            long sequence,
            long queuedNanos
    ) {
        PendingChunk {
            if (key == null || value == null) {
                throw new IllegalArgumentException("pending chunk requires key and value");
            }
            if (sequence <= 0L) {
                throw new IllegalArgumentException("sequence must be positive");
            }
            if (sourceFlags == 0) {
                throw new IllegalArgumentException("pending chunk source flags must not be zero");
            }
            if (queuedNanos <= 0L) {
                throw new IllegalArgumentException("pending chunk queuedNanos must be positive");
            }
        }

        String sourceFlagsAsLogFragment() {
            return sourceFlagsAsLogFragment(sourceFlags);
        }

        static String sourceFlagsAsLogFragment(int sourceFlags) {
            return "0x" + Integer.toHexString(sourceFlags);
        }
    }

    static final class PendingSectionRefreshes<T> {
        private final LinkedHashMap<SectionKey, PendingSectionRefresh<T>> pendingSections = new LinkedHashMap<>();
        private Set<SectionKey> cachedKeySnapshot = Set.of();
        private boolean keySnapshotDirty;
        private long nextPendingSequence = 1L;
        private long nextMutationGeneration = 1L;
        private long cameraPriorityDrainFrames;

        synchronized void enqueue(SectionKey key, T value, int sectionY, int sourceFlags) {
            if (key == null || value == null) {
                throw new IllegalArgumentException("pending section refresh requires key and value");
            }
            if ((sourceFlags & (SceneUpdateBatch.SOURCE_RENDER_DIRTY | SceneUpdateBatch.SOURCE_BLOCK_MUTATION)) == 0) {
                throw new IllegalArgumentException("pending section refresh requires a supported dirty source");
            }
            PendingSectionRefresh<T> previous = pendingSections.get(key);
            long sequence = previous == null ? nextPendingSequence() : previous.sequence();
            int mergedSourceFlags = sourceFlags | (previous == null ? 0 : previous.sourceFlags());
            long mutationGeneration = (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0
                    ? nextMutationGeneration()
                    : previous == null ? 0L : previous.mutationGeneration();
            pendingSections.put(
                    key,
                    new PendingSectionRefresh<>(
                            key,
                            value,
                            sectionY,
                            mergedSourceFlags,
                            sequence,
                            mutationGeneration
                    )
            );
            keySnapshotDirty |= previous == null;
        }

        synchronized List<PendingSectionRefresh<T>> peek(int maxSections, RendererFrameState frameState) {
            if (maxSections < 0) {
                throw new IllegalArgumentException("maxSections must not be negative");
            }
            int selectedCount = Math.min(maxSections, pendingSections.size());
            if (selectedCount <= 0) {
                return List.of();
            }
            List<SectionKey> selectedKeys = selectPendingSectionKeys(selectedCount, frameState);
            List<PendingSectionRefresh<T>> selectedSections = new ArrayList<>(selectedKeys.size());
            for (SectionKey key : selectedKeys) {
                PendingSectionRefresh<T> pending = pendingSections.get(key);
                if (pending != null) {
                    selectedSections.add(pending);
                }
            }
            return List.copyOf(selectedSections);
        }

        synchronized List<PendingSectionRefresh<T>> drain(int maxSections, RendererFrameState frameState) {
            if (maxSections < 0) {
                throw new IllegalArgumentException("maxSections must not be negative");
            }
            int selectedCount = Math.min(maxSections, pendingSections.size());
            if (selectedCount <= 0) {
                return List.of();
            }

            List<SectionKey> selectedKeys = selectPendingSectionKeys(selectedCount, frameState);
            List<PendingSectionRefresh<T>> selectedSections = new ArrayList<>(selectedKeys.size());
            for (SectionKey key : selectedKeys) {
                PendingSectionRefresh<T> pending = pendingSections.remove(key);
                if (pending != null) {
                    selectedSections.add(pending);
                }
            }
            keySnapshotDirty |= !selectedSections.isEmpty();
            return selectedSections;
        }

        synchronized PendingSectionRefresh<T> drainOne(RendererFrameState frameState) {
            List<PendingSectionRefresh<T>> selected = drain(1, frameState);
            return selected.isEmpty() ? null : selected.get(0);
        }

        synchronized int pendingSections() {
            return pendingSections.size();
        }

        synchronized Set<SectionKey> snapshotKeys() {
            if (keySnapshotDirty) {
                /*
                 * Set.copyOf(Collection) first materializes a hash-backed
                 * uniqueness set on this JDK. Membership is already unique in
                 * the LinkedHashMap, so publish directly as SetN and avoid one
                 * transient HashMap node per pending section per frame.
                 */
                cachedKeySnapshot = Set.of(pendingSections.keySet().toArray(SectionKey[]::new));
                keySnapshotDirty = false;
            }
            return cachedKeySnapshot;
        }

        synchronized int sourceFlagsFor(SectionKey key) {
            PendingSectionRefresh<T> pending = pendingSections.get(key);
            return pending == null ? 0 : pending.sourceFlags();
        }

        synchronized long mutationGenerationFor(SectionKey key) {
            PendingSectionRefresh<T> pending = pendingSections.get(key);
            return pending == null ? 0L : pending.mutationGeneration();
        }

        synchronized Map<SectionKey, Long> snapshotMutationGenerations() {
            if (pendingSections.isEmpty()) {
                return Map.of();
            }
            LinkedHashMap<SectionKey, Long> generations = new LinkedHashMap<>();
            for (PendingSectionRefresh<T> pending : pendingSections.values()) {
                if (pending.mutationGeneration() > 0L) {
                    generations.put(pending.key(), pending.mutationGeneration());
                }
            }
            return generations.isEmpty() ? Map.of() : Map.copyOf(generations);
        }

        synchronized boolean removeMutationCoveredBy(SectionKey key, long admittedMutationGeneration) {
            if (key == null || admittedMutationGeneration <= 0L) {
                return false;
            }
            PendingSectionRefresh<T> pending = pendingSections.get(key);
            if (pending == null
                    || pending.mutationGeneration() <= 0L
                    || pending.mutationGeneration() > admittedMutationGeneration) {
                return false;
            }
            pendingSections.remove(key);
            keySnapshotDirty = true;
            return true;
        }

        synchronized void restoreMutationGeneration(
                SectionKey key,
                T value,
                int sectionY,
                int sourceFlags,
                long mutationGeneration
        ) {
            if (key == null || value == null || mutationGeneration <= 0L
                    || (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) == 0) {
                throw new IllegalArgumentException("restored mutation source requires an exact positive generation");
            }
            PendingSectionRefresh<T> previous = pendingSections.get(key);
            if (previous != null && previous.mutationGeneration() > mutationGeneration) {
                return;
            }
            long sequence = previous == null ? nextPendingSequence() : previous.sequence();
            int mergedFlags = sourceFlags | (previous == null ? 0 : previous.sourceFlags());
            pendingSections.put(
                    key,
                    new PendingSectionRefresh<>(
                            key,
                            value,
                            sectionY,
                            mergedFlags,
                            sequence,
                            mutationGeneration
                    )
            );
            keySnapshotDirty |= previous == null;
        }

        synchronized PendingSectionRefresh<T> remove(SectionKey key) {
            PendingSectionRefresh<T> removed = pendingSections.remove(key);
            keySnapshotDirty |= removed != null;
            return removed;
        }

        synchronized boolean hasPending() {
            return !pendingSections.isEmpty();
        }

        synchronized void clear() {
            pendingSections.clear();
            cachedKeySnapshot = Set.of();
            keySnapshotDirty = false;
            nextPendingSequence = 1L;
            cameraPriorityDrainFrames = 0L;
        }

        private List<SectionKey> selectPendingSectionKeys(int selectedCount, RendererFrameState frameState) {
            RendererFrameState effectiveFrameState = frameState == null ? RendererFrameState.unavailable() : frameState;
            if (!effectiveFrameState.valid() || pendingSections.size() <= selectedCount) {
                return oldestPendingSectionKeys(selectedCount);
            }

            cameraPriorityDrainFrames++;
            LinkedHashSet<SectionKey> selected = new LinkedHashSet<>(selectedCount);
            addOldestPendingSectionKeys(selected, fairDrainSlots(selectedCount));
            addNearestPendingSectionKeys(selected, selectedCount, effectiveFrameState);
            return new ArrayList<>(selected);
        }

        /**
         * Selects only the bounded publication required by this drain.
         *
         * <p>The old path copied and TimSorted the entire dirty-section backlog
         * even though interactive mutation normally drains one entry. That made
         * a burst of block/light updates perform work proportional to every
         * pending section on every frame. This bounded max-heap retains only
         * the best {@code selectedCount} entries while scanning the owner
         * publication once. Work is {@code O(N log K)} and memory is
         * {@code O(K)}, so an explicitly raised drain budget cannot turn the
         * scheduler into the quadratic insertion path that a sorted frontier
         * would create. Final ordering remains byte-for-byte equivalent to the
         * previous comparator.</p>
         */
        private void addNearestPendingSectionKeys(
                LinkedHashSet<SectionKey> selected,
                int selectedCount,
                RendererFrameState frameState
        ) {
            int prioritySlots = selectedCount - selected.size();
            if (prioritySlots <= 0) {
                return;
            }
            int boundedSlots = Math.min(prioritySlots, pendingSections.size() - selected.size());
            if (boundedSlots <= 0) {
                return;
            }
            SectionPriorityComparator<T> priority = new SectionPriorityComparator<>(
                    CameraChunk.from(frameState),
                    blockToSectionCoord(frameState.cameraY())
            );
            PriorityQueue<Map.Entry<SectionKey, PendingSectionRefresh<T>>> nearest =
                    new PriorityQueue<>(boundedSlots, priority.reversed());
            for (Map.Entry<SectionKey, PendingSectionRefresh<T>> candidate : pendingSections.entrySet()) {
                if (selected.contains(candidate.getKey())) {
                    continue;
                }
                if (nearest.size() < boundedSlots) {
                    nearest.add(candidate);
                } else if (priority.compare(candidate, nearest.peek()) < 0) {
                    nearest.poll();
                    nearest.add(candidate);
                }
            }
            ArrayList<Map.Entry<SectionKey, PendingSectionRefresh<T>>> ordered = new ArrayList<>(nearest);
            ordered.sort(priority);
            for (Map.Entry<SectionKey, PendingSectionRefresh<T>> entry : ordered) {
                selected.add(entry.getKey());
            }
        }

        private List<SectionKey> oldestPendingSectionKeys(int count) {
            LinkedHashSet<SectionKey> selected = new LinkedHashSet<>(count);
            addOldestPendingSectionKeys(selected, count);
            return new ArrayList<>(selected);
        }

        private void addOldestPendingSectionKeys(Set<SectionKey> selected, int count) {
            if (count <= 0) {
                return;
            }
            for (SectionKey key : pendingSections.keySet()) {
                if (selected.size() >= count || selected.size() >= pendingSections.size()) {
                    return;
                }
                selected.add(key);
            }
        }

        private int fairDrainSlots(int selectedCount) {
            if (cameraPriorityDrainFrames % CHUNK_PRIORITY_FAIR_DRAIN_INTERVAL != 0L) {
                return 0;
            }
            if (selectedCount <= 1) {
                return selectedCount;
            }
            return Math.max(1, selectedCount / CHUNK_PRIORITY_FAIR_QUOTA_DIVISOR);
        }

        private long nextPendingSequence() {
            if (nextPendingSequence == Long.MAX_VALUE) {
                renumberPendingSections();
            }
            return nextPendingSequence++;
        }

        private long nextMutationGeneration() {
            if (nextMutationGeneration == Long.MAX_VALUE) {
                throw new IllegalStateException("section mutation generation space exhausted");
            }
            return nextMutationGeneration++;
        }

        private void renumberPendingSections() {
            long sequence = 1L;
            for (Map.Entry<SectionKey, PendingSectionRefresh<T>> entry : pendingSections.entrySet()) {
                PendingSectionRefresh<T> pending = entry.getValue();
                entry.setValue(new PendingSectionRefresh<>(
                        pending.key(),
                        pending.value(),
                        pending.sectionY(),
                        pending.sourceFlags(),
                        sequence++,
                        pending.mutationGeneration()
                ));
            }
            nextPendingSequence = sequence;
        }
    }

    record PendingSectionRefresh<T>(
            SectionKey key,
            T value,
            int sectionY,
            int sourceFlags,
            long sequence,
            long mutationGeneration
    ) {
        PendingSectionRefresh {
            if (key == null || value == null) {
                throw new IllegalArgumentException("pending section refresh requires key and value");
            }
            if (sectionY != key.y()) {
                throw new IllegalArgumentException("pending section refresh sectionY must match key");
            }
            if ((sourceFlags & (SceneUpdateBatch.SOURCE_RENDER_DIRTY | SceneUpdateBatch.SOURCE_BLOCK_MUTATION)) == 0) {
                throw new IllegalArgumentException("pending section refresh requires a supported dirty source");
            }
            if (sequence <= 0L) {
                throw new IllegalArgumentException("sequence must be positive");
            }
            boolean mutationSource = (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
            if (mutationSource != (mutationGeneration > 0L)) {
                throw new IllegalArgumentException(
                        "pending block-mutation flags and mutation generation must be published together"
                );
            }
        }
    }

    private record CameraChunk(int x, int z) {
        static CameraChunk from(RendererFrameState frameState) {
            return new CameraChunk(blockToChunkCoord(frameState.cameraX()), blockToChunkCoord(frameState.cameraZ()));
        }
    }

    private static <T> Comparator<PendingChunk<T>> cameraPriorityComparator(
            RendererFrameState frameState
    ) {
        CameraChunk cameraChunk = CameraChunk.from(frameState);
        return Comparator
                .comparingLong((PendingChunk<T> pending) ->
                        chunkManhattanDistance(pending.key(), cameraChunk))
                .thenComparingLong(PendingChunk::sequence)
                .thenComparingInt(pending -> pending.key().x())
                .thenComparingInt(pending -> pending.key().z());
    }

    private static long chunkManhattanDistance(ChunkKey key, CameraChunk cameraChunk) {
        return absDifference(key.x(), cameraChunk.x()) + absDifference(key.z(), cameraChunk.z());
    }

    private static <T> int compareSectionPriority(
            Map.Entry<SectionKey, PendingSectionRefresh<T>> left,
            Map.Entry<SectionKey, PendingSectionRefresh<T>> right,
            CameraChunk cameraChunk,
            int cameraSectionY
    ) {
        int comparison = Long.compare(
                sectionManhattanDistance(left.getKey(), cameraChunk, cameraSectionY),
                sectionManhattanDistance(right.getKey(), cameraChunk, cameraSectionY)
        );
        if (comparison != 0) {
            return comparison;
        }
        comparison = Long.compare(left.getValue().sequence(), right.getValue().sequence());
        if (comparison != 0) {
            return comparison;
        }
        comparison = Integer.compare(left.getKey().x(), right.getKey().x());
        if (comparison != 0) {
            return comparison;
        }
        comparison = Integer.compare(left.getKey().y(), right.getKey().y());
        return comparison != 0 ? comparison : Integer.compare(left.getKey().z(), right.getKey().z());
    }

    private static final class SectionPriorityComparator<T>
            implements Comparator<Map.Entry<SectionKey, PendingSectionRefresh<T>>> {
        private final CameraChunk cameraChunk;
        private final int cameraSectionY;

        private SectionPriorityComparator(CameraChunk cameraChunk, int cameraSectionY) {
            this.cameraChunk = Objects.requireNonNull(cameraChunk, "cameraChunk");
            this.cameraSectionY = cameraSectionY;
        }

        @Override
        public int compare(
                Map.Entry<SectionKey, PendingSectionRefresh<T>> left,
                Map.Entry<SectionKey, PendingSectionRefresh<T>> right
        ) {
            return compareSectionPriority(left, right, cameraChunk, cameraSectionY);
        }
    }

    private static long sectionManhattanDistance(SectionKey key, CameraChunk cameraChunk, int cameraSectionY) {
        return absDifference(key.x(), cameraChunk.x())
                + absDifference(key.y(), cameraSectionY)
                + absDifference(key.z(), cameraChunk.z());
    }

    private static long absDifference(int first, int second) {
        return Math.abs((long) first - second);
    }

    private static int blockToChunkCoord(double blockCoord) {
        double chunkCoord = Math.floor(blockCoord / 16.0D);
        if (chunkCoord <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        if (chunkCoord >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) chunkCoord;
    }

    private static int blockToSectionCoord(double blockCoord) {
        double sectionCoord = Math.floor(blockCoord / SectionVoxelSnapshot.SECTION_SIZE);
        if (sectionCoord <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        if (sectionCoord >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) sectionCoord;
    }

    private static int blockToSectionCoord(long blockCoord) {
        long sectionCoord = Math.floorDiv(blockCoord, (long) SectionVoxelSnapshot.SECTION_SIZE);
        if (sectionCoord <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        if (sectionCoord >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) sectionCoord;
    }
}
