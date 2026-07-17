package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.diagnostics.RtMaterialDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtTakeoverTimeline;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtFirstFrontCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.RtSceneCausalityRecorder;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtCommandContext;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtMaterialState;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtSceneMaterialTable;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Renderer section mesh 到 Vulkan BLAS 的第一层生产缓存。
 *
 * <p>这个缓存只持有已经 build 完成的 BLAS storage。vertex/index upload buffer 和 scratch
 * buffer 都是构建过程临时资源，会在同步提交完成后立即释放。入站 mesh 先进入有预算的
 * pending queue：世界初次加载可能一次带来数千个 section，直接在 render thread 上同步
 * build 会造成秒级卡死；分帧推进可以让当前同步 Vulkan 提交流程保持简单，同时把最危险的
 * stall 面积压到一个明确、可调的预算边界内。</p>
 */
public final class RtSectionBlasCache implements AutoCloseable {
    private static final int TLAS_INPUT_MISS_COLD = 1;
    private static final int TLAS_INPUT_MISS_ACTIVE_VIEW = 1 << 1;
    private static final int TLAS_INPUT_MISS_SCENE = 1 << 2;
    private static final int TLAS_INPUT_MISS_GEOMETRY = 1 << 3;
    private static final int TLAS_INPUT_MISS_MATERIAL = 1 << 4;
    private static final int TLAS_INPUT_MISS_TEXTURE = 1 << 5;
    private static final int TLAS_INPUT_MISS_PENDING_BUILDS = 1 << 6;
    private static final int TLAS_INPUT_MISS_PENDING_TRIANGLES = 1 << 7;
    private static final int TLAS_INPUT_MISS_CACHED_TRIANGLES = 1 << 8;
    private static final int DEFAULT_MAX_BUILDS_PER_FRAME = 128;
    private static final long DEFAULT_MAX_TRIANGLES_PER_FRAME = 3_072_000L;
    private static final int DEFAULT_MAX_ASYNC_BUILDS_IN_FLIGHT = 12;
    private static final int DEFAULT_MAX_ASYNC_BUILD_SECTIONS_IN_FLIGHT = 512;
    private static final long DEFAULT_MAX_ASYNC_BUILD_BYTES_IN_FLIGHT = 1024L * 1024L * 1024L;
    private static final int BACKGROUND_ASYNC_BUILD_CAPACITY_DIVISOR = 4;
    private static final int ACTIVE_TLAS_INSTANCE_CACHE_MAX_ENTRIES = 65_536;
    /*
     * Source lookahead admits work before it becomes the next immutable
     * successor. Once that work is promoted, the single recording executor
     * cannot merge its already-admitted tiny batches; an 8-section cap then
     * limits visible terrain convergence to roughly one small recording at a
     * time. Keep a bounded preemptible background window large enough to cover
     * one complete 64-section successor while amortizing command recording and
     * Vulkan submission for an RTX-class device.
     * Foreground ownership, adaptive frame limits and the async-capacity
     * reservation remain the hard latency and memory boundaries.
     */
    private static final int BACKGROUND_SUBMISSION_MAX_SECTIONS = 32;
    private static final long BACKGROUND_SUBMISSION_MAX_TRIANGLES = 384_000L;
    private static final long TARGET_BUILD_NANOS = 4_000_000L;
    private static final long HIGH_BUILD_NANOS = 8_000_000L;
    private static final int MIN_ADAPTIVE_BUILDS_PER_FRAME = 1;
    private static final long MIN_ADAPTIVE_TRIANGLES_PER_FRAME = 12_000L;
    private static final String MAX_BUILDS_PER_FRAME_PROPERTY = "mcvulkanrt.rt.sectionBlas.maxBuildsPerFrame";
    private static final String MAX_TRIANGLES_PER_FRAME_PROPERTY = "mcvulkanrt.rt.sectionBlas.maxTrianglesPerFrame";
    private static final String MAX_ASYNC_BUILDS_IN_FLIGHT_PROPERTY =
            "mcvulkanrt.rt.sectionBlas.maxAsyncBuildsInFlight";
    private static final String MAX_ASYNC_BUILD_SECTIONS_IN_FLIGHT_PROPERTY =
            "mcvulkanrt.rt.sectionBlas.maxAsyncBuildSectionsInFlight";
    private static final String MAX_ASYNC_BUILD_BYTES_IN_FLIGHT_PROPERTY =
            "mcvulkanrt.rt.sectionBlas.maxAsyncBuildBytesInFlight";
    private static final String MAX_PENDING_SECTIONS_PROPERTY = "mcvulkanrt.rt.sectionBlas.maxPendingSections";
    private static final String MAX_PENDING_BYTES_PROPERTY = "mcvulkanrt.rt.sectionBlas.maxPendingBytes";
    private static final String MAX_CACHED_SECTIONS_PROPERTY = "mcvulkanrt.rt.sectionBlas.maxCachedSections";
    private static final String MAX_CACHED_BYTES_PROPERTY = "mcvulkanrt.rt.sectionBlas.maxCachedBytes";
    private static final String MAX_CACHED_SOURCE_MESH_BYTES_PROPERTY =
            "mcvulkanrt.rt.sectionBlas.maxCachedSourceMeshBytes";
    private static final String MAX_VIEW_INSTANCES_PROPERTY = "mcvulkanrt.rt.view.maxSectionInstances";
    private static final String MAX_FAR_FIELD_INSTANCES_PROPERTY =
            "mcvulkanrt.rt.view.maxFarFieldInstances";
    private static final int DEFAULT_MAX_FAR_FIELD_INSTANCES = 256;
    private static final String VIEW_INSTANCE_RETENTION_MARGIN_PROPERTY =
            "mcvulkanrt.rt.view.instanceRetentionMargin";
    private static final int DEFAULT_VIEW_INSTANCE_RETENTION_MARGIN = 32;

    private final VkDevice device;
    private final long allocator;
    private final RtCommandContext commandContext;
    private final int scratchAlignmentBytes;
    private final int maxBuildsPerFrame;
    private final long maxTrianglesPerFrame;
    private final int configuredMaxAsyncBuildsInFlight;
    private final int effectiveMaxAsyncBuildsInFlight;
    private final int maxAsyncBuildSectionsInFlight;
    private final long maxAsyncBuildBytesInFlight;
    private final int maxPendingSections;
    private final long maxPendingBytes;
    private final int configuredMaxCachedSections;
    private int effectiveMaxCachedSections;
    private final long maxCachedBytes;
    private final long maxCachedSourceMeshBytes = positiveLongProperty(
            MAX_CACHED_SOURCE_MESH_BYTES_PROPERTY,
            SceneCacheBudget.DEFAULT.meshBytes()
    );
    private final int maxViewInstances = positiveIntProperty(
            MAX_VIEW_INSTANCES_PROPERTY,
            SceneDatabase.configuredResidentSectionCapacity()
    );
    private final int maxFarFieldInstances = positiveIntProperty(
            MAX_FAR_FIELD_INSTANCES_PROPERTY,
            DEFAULT_MAX_FAR_FIELD_INSTANCES
    );
    private final int viewInstanceRetentionMargin = positiveIntProperty(
            VIEW_INSTANCE_RETENTION_MARGIN_PROPERTY,
            DEFAULT_VIEW_INSTANCE_RETENTION_MARGIN
    );
    private final AdaptiveBuildBudget adaptiveBuildBudget;
    private final RtPendingBlasBuildQueue pendingBuilds;
    private final PendingBuildOwnership pendingBuildOwnership = new PendingBuildOwnership();
    private final Map<SectionKey, RtAccelerationStructure> sections = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<SectionKey, Integer> sectionTriangleCounts = new HashMap<>();
    private final Map<SectionKey, Long> sectionBlasStorageBytes = new HashMap<>();
    private final Map<SectionKey, RtSceneMaterialTable.SectionMaterial> sectionMaterials = new HashMap<>();
    private final Map<SectionKey, RtSceneMaterialTable.SectionMaterial> sourceMeshMaterials = new HashMap<>();
    /*
     * CPU meshes are an LRU staging layer, not the lifetime authority for a
     * published BLAS. Access ordering lets the source budget shed completed or
     * no-longer-queued payloads first under a 32-chunk streaming burst.
     */
    private final Map<SectionKey, SectionTriangleMesh> sectionSourceMeshes = new LinkedHashMap<>(16, 0.75f, true);
    /* Exact BLAS slots remain resident after their CPU upload payload is released. */
    private final Set<SectionKey> residentSectionKeys = new LinkedHashSet<>();
    private final Map<SectionKey, Long> sectionGeometryGenerations = new HashMap<>();
    /** Requested source revision; may be ahead of the BLAS currently bound in a TLAS. */
    private final Map<SectionKey, Long> desiredSectionContentRevisions = new HashMap<>();
    /** Revision represented by the live BLAS, safe to publish into a shared frame. */
    private final Map<SectionKey, Long> activeSectionContentRevisions = new HashMap<>();
    /** Diagnostic-only provenance for the newest requested source generation. */
    private final Map<SectionKey, Integer> desiredSectionSourceFlags = new HashMap<>();
    private final Map<SectionKey, Long> sectionMaterialGenerations = new HashMap<>();
    private final RtMaterialState<SectionKey> materialState = new RtMaterialState<>();
    /*
     * These consumers observe different availability contracts.  Warm-up
     * chooses source meshes that still need an exact BLAS, while the active
     * TLAS can only admit completed BLASes.  Sharing one revision-keyed plan
     * made the two callers evict each other's immutable snapshot every frame,
     * which recreated the complete Set/sort pipeline in otherwise stable
     * scenes.  Keep the plans independent, like UE's persistent primitive
     * registration versus per-view RT instance consumption.
     */
    private final RtSectionInstanceAdmission warmupInstanceAdmission;
    private final RtSectionInstanceAdmission activeInstanceAdmission;
    private final RtFarFieldBlasCache farFieldBlasCache;
    private final RtFarFieldBlasCache.RevisionSink farFieldRevisionSink =
            new RtFarFieldBlasCache.RevisionSink() {
                @Override
                public long advanceResourceRevision() {
                    return RtSectionBlasCache.this.advanceResourceRevision();
                }

                @Override
                public void advanceMaterialRevision() {
                    materialRevision = Math.incrementExact(materialRevision);
                }

                @Override
                public long currentResourceRevision() {
                    return geometryRevision;
                }

                @Override
                public long currentSceneRevision() {
                    return sceneRevision;
                }
            };
    private final List<RetiredSectionBlas> retiredSectionBlases = new ArrayList<>();
    private final List<PendingSectionBlasBuild> pendingAsyncBuilds = new ArrayList<>();
    private final List<PendingSectionBlasRecording> pendingAsyncRecordings = new ArrayList<>();
    /*
     * Ownership is a diagnostic/readiness publication, not mutable scheduler
     * state. Keep its immutable seven-set snapshot until one owning lifecycle
     * generation advances; repeated frame diagnostics then remain O(1) and
     * allocation-free without exposing any backing map or queue view.
     */
    private final NativeTerrainOwnershipCache terrainOwnershipCache = new NativeTerrainOwnershipCache();
    private final ThreadPoolExecutor asyncBuildSubmissionExecutor = createBuildSubmissionExecutor();
    private final AtomicLong nextBuildSubmissionSequence = new AtomicLong();
    private final FirstFrontBlasFlightRecorder firstFrontFlightRecorder = new FirstFrontBlasFlightRecorder();
    private final EnqueueTiming enqueueTiming = new EnqueueTiming();
    private RendererViewState viewState = RendererViewState.allResident();
    private Set<SectionKey> retainedPresentationSectionKeys = Set.of();
    /*
     * A zero-triangle successor is a topology result, not an authoritative
     * Minecraft removal. Keep the committed BLAS alive until presentation
     * releases that generation; otherwise one empty successor can punch a hole
     * in every mixed TLAS built while the atomic successor is still incomplete.
     */
    private final Set<SectionKey> deferredEmptySectionRemovals = new HashSet<>();
    /** Interactive topology edits preempt streaming without bypassing global memory limits. */
    private final Set<SectionKey> interactiveBuildPrioritySectionKeys = new LinkedHashSet<>();
    private Set<SectionKey> authoritativeForegroundSectionKeys = Set.of();
    private Set<SectionKey> buildPrioritySectionKeys = Set.of();
    private long sourceMeshMembershipRevision;
    private long recordingMembershipRevision;
    private long gpuInFlightMembershipRevision;
    private long authoritativeForegroundMembershipRevision;
    private ActiveViewSnapshot cachedActiveView = ActiveViewSnapshot.empty();
    private List<ActiveInstanceIdentity> activeInstanceIdentities = List.of();
    private final Map<Object, ActiveInstanceIdentity> activeIdentityCache = new HashMap<>();
    private final Map<ActiveInstanceIdentity, RtAccelerationStructure.TlasInstance> activeTlasInstanceCache =
            new LinkedHashMap<>();
    private final RtMaterialState.Composer materialComposer = new RtMaterialState.Composer();
    /*
     * A world-TLAS scheduler may query readiness many times between actual
     * section/material changes.  Keep the complete immutable input persistent
     * like UE's per-view RT instance array, rather than rebuilding Java lists
     * merely to rediscover identical BLAS addresses and material slots.
     */
    private TlasBuildInput cachedTlasBuildInput;
    private ActiveViewSnapshot cachedTlasBuildInputView;
    private long cachedTlasBuildInputSceneRevision = -1L;
    private long cachedTlasBuildInputGeometryRevision = -1L;
    private long cachedTlasBuildInputMaterialRevision = -1L;
    private long cachedTlasBuildInputTextureRevision = -1L;
    private int cachedTlasBuildInputPendingBuilds = -1;
    private long cachedTlasBuildInputPendingTriangles = -1L;
    private long cachedTlasBuildInputCachedTriangles = -1L;
    private long tlasBuildInputCacheHits;
    private long tlasBuildInputCacheMisses;
    private long tlasBuildInputColdMisses;
    private long tlasBuildInputActiveViewMisses;
    private long tlasBuildInputSceneMisses;
    private long tlasBuildInputGeometryMisses;
    private long tlasBuildInputMaterialMisses;
    private long tlasBuildInputTextureMisses;
    private long tlasBuildInputPendingBuildMisses;
    private long tlasBuildInputPendingTriangleMisses;
    private long tlasBuildInputCachedTriangleMisses;
    private Map<SectionKey, Long> cachedActiveSectionContentRevisions = Map.of();
    private ActiveViewSnapshot cachedContentRevisionView = ActiveViewSnapshot.empty();
    private long cachedContentRevisionSceneRevision = -1L;
    private long cachedContentRevisionGeometryRevision = -1L;
    private long cachedContentRevisionMaterialRevision = -1L;
    private long cachedActiveViewGeometryRevision = -1L;
    private long cachedActiveViewMaterialRevision = -1L;
    private long cachedRendererViewRevision = -1L;
    private boolean cachedAdmissionRequiresView;
    private RendererViewState cachedAdmissionViewState = RendererViewState.allResident();
    private long appliedBatches;
    private long buildPasses;
    private long budgetLimitedPasses;
    private long asyncBuildSubmissions;
    private long asyncBuildWorkerStarts;
    private long asyncBuildWorkerCompletions;
    private long asyncBuildWorkerFailures;
    private long asyncBuildCompletions;
    private long asyncBuildPollsNotReady;
    private long asyncBuildResultDiscards;
    private long asyncBuildCloseWaits;
    private long asyncBuildBlockedPasses;
    private long foregroundPriorityBuilds;
    private long backgroundBuildReservationDeferrals;
    private long backgroundQueueHeadDeferrals;
    private long builtSections;
    private long removedSections;
    private long emptyMeshes;
    private long fullResyncClears;
    private long cachedTriangles;
    private long cachedBlasBytes;
    private long cachedSourceMeshBytes;
    private long peakCachedBlasBytes;
    private long evictedCachedSections;
    private long totalTrianglesBuilt;
    private long retiredSectionBlasesClosed;
    private long retiredSectionBlasBytes;
    private long peakRetiredSectionBlasBytes;
    private long lastBuildBatchMillis;
    private long maxBuildBatchMillis;
    private long totalBuildBatchMillis;
    private long lastAsyncBuildLatencyMillis;
    private long maxAsyncBuildLatencyMillis;
    private long totalAsyncBuildLatencyMillis;
    private long lastAsyncWorkerSubmitMillis;
    private long maxAsyncWorkerSubmitMillis;
    private long totalAsyncWorkerSubmitMillis;
    private long lastAsyncWorkerSequence = -1L;
    private int lastAsyncWorkerSections;
    private long lastAsyncWorkerTriangles;
    private int lastBuildBatchSections;
    private long lastBuildBatchTriangles;
    private long geometryRevision;
    private long sceneRevision;
    private long materialRevision;
    private long activeViewCacheHits;
    private long activeViewRebuilds;
    private long activeViewGeometryInvalidations;
    private long activeViewMaterialInvalidations;
    private long activeViewRendererViewInvalidations;
    private long activeViewAdmissionMicros;
    private long activeViewFarFieldMicros;
    private long activeViewCollectSortMicros;
    private long activeViewCoverageMicros;
    private long activeViewIdentityChanges;
    private long activeViewIdentityAdded;
    private long activeViewIdentityRemoved;
    private long activeViewLastIdentityChanges;
    private long activeViewLastIdentityAdded;
    private long activeViewLastIdentityRemoved;
    private int activeViewLastSourceSectionCount;
    private int activeViewLastBaseCapacity;
    private boolean activeViewLastAdmissionRequiresView;
    private boolean activeViewLastCachedAdmissionRequiresView;
    private boolean activeViewLastGeometryChanged;
    private boolean activeViewLastMaterialChanged;
    private boolean activeViewLastAdmissionInputsChanged;
    private long activeViewWindowStartNanos;
    private long activeViewLastCacheHits;
    private long activeViewLastRebuilds;
    private long activeViewLastGeometryInvalidations;
    private long activeViewLastMaterialInvalidations;
    private long activeViewLastRendererViewInvalidations;
    private long activeViewLastAdmissionMicros;
    private long activeViewLastFarFieldMicros;
    private long activeViewLastCollectSortMicros;
    private long activeViewLastCoverageMicros;
    private long activeViewLastAdmissionPlanCacheHits;
    private long activeViewLastAdmissionPlanCacheMisses;
    private long activeViewLastAdmissionMembershipSnapshotHits;
    private long activeViewLastAdmissionMembershipSnapshotMisses;
    private long activeViewLastAdmissionPlanInvocations;
    private long activeViewLastAdmissionPlanBuilds;
    private long activeViewLastWarmupPlanInvocations;
    private long activeViewLastWarmupPlanBuilds;
    private long activeViewLastTlasBuildStatsCalls;
    private long activeViewLastTlasBuildInputCalls;
    private long activeViewLastTlasBuildInputCacheHits;
    private long activeViewLastTlasBuildInputCacheMisses;
    private long activeViewLastTlasBuildInputColdMisses;
    private long activeViewLastTlasBuildInputActiveViewMisses;
    private long activeViewLastTlasBuildInputSceneMisses;
    private long activeViewLastTlasBuildInputGeometryMisses;
    private long activeViewLastTlasBuildInputMaterialMisses;
    private long activeViewLastTlasBuildInputTextureMisses;
    private long activeViewLastTlasBuildInputPendingBuildMisses;
    private long activeViewLastTlasBuildInputPendingTriangleMisses;
    private long activeViewLastTlasBuildInputCachedTriangleMisses;
    private long warmupPlanInvocations;
    private long tlasBuildStatsCalls;
    private long tlasBuildInputCalls;
    private final FrameBudgetTiming frameBudgetTiming = new FrameBudgetTiming();
    private long sourceGeneration;
    /** Changes only when a section gains or loses renderer-owned residency. */
    private long residentSectionMembershipRevision;
    /** Changes only when a source key gains or loses its completed exact BLAS. */
    private long completedBlasMembershipRevision;
    private long lastFirstFrontProgressSignature = Long.MIN_VALUE;
    private boolean lastFirstFrontProgressComplete;
    private long nextFirstFrontProgressLogNanos;
    private boolean closed;

    public RtSectionBlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes
    ) {
        this(
                device,
                allocator,
                commandContext,
                scratchAlignmentBytes,
                positiveIntProperty(MAX_BUILDS_PER_FRAME_PROPERTY, DEFAULT_MAX_BUILDS_PER_FRAME),
                positiveLongProperty(MAX_TRIANGLES_PER_FRAME_PROPERTY, DEFAULT_MAX_TRIANGLES_PER_FRAME),
                positiveIntProperty(MAX_ASYNC_BUILDS_IN_FLIGHT_PROPERTY, DEFAULT_MAX_ASYNC_BUILDS_IN_FLIGHT),
                positiveIntProperty(
                        MAX_ASYNC_BUILD_SECTIONS_IN_FLIGHT_PROPERTY,
                        DEFAULT_MAX_ASYNC_BUILD_SECTIONS_IN_FLIGHT
                ),
                positiveLongProperty(
                        MAX_ASYNC_BUILD_BYTES_IN_FLIGHT_PROPERTY,
                        DEFAULT_MAX_ASYNC_BUILD_BYTES_IN_FLIGHT
                ),
                positiveIntProperty(MAX_PENDING_SECTIONS_PROPERTY, SceneCacheBudget.DEFAULT.maxRtPendingMeshSections()),
                positiveLongProperty(MAX_PENDING_BYTES_PROPERTY, SceneCacheBudget.DEFAULT.maxRtPendingMeshBytes()),
                positiveIntProperty(MAX_CACHED_SECTIONS_PROPERTY, SceneCacheBudget.DEFAULT.maxRtCachedMeshSections()),
                positiveLongProperty(MAX_CACHED_BYTES_PROPERTY, SceneCacheBudget.DEFAULT.maxRtCachedBlasBytes())
        );
    }

    RtSectionBlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes,
            int maxBuildsPerFrame,
            long maxTrianglesPerFrame,
            int maxPendingSections,
            long maxPendingBytes,
            int maxCachedSections,
            long maxCachedBytes
    ) {
        this(
                device,
                allocator,
                commandContext,
                scratchAlignmentBytes,
                maxBuildsPerFrame,
                maxTrianglesPerFrame,
                DEFAULT_MAX_ASYNC_BUILDS_IN_FLIGHT,
                DEFAULT_MAX_ASYNC_BUILD_SECTIONS_IN_FLIGHT,
                DEFAULT_MAX_ASYNC_BUILD_BYTES_IN_FLIGHT,
                maxPendingSections,
                maxPendingBytes,
                maxCachedSections,
                maxCachedBytes
        );
    }

    RtSectionBlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes,
            int maxBuildsPerFrame,
            long maxTrianglesPerFrame,
            int maxAsyncBuildsInFlight,
            int maxAsyncBuildSectionsInFlight,
            long maxAsyncBuildBytesInFlight,
            int maxPendingSections,
            long maxPendingBytes,
            int maxCachedSections,
            long maxCachedBytes
    ) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
        this.commandContext = Objects.requireNonNull(commandContext, "commandContext");
        if (scratchAlignmentBytes <= 0) {
            throw new IllegalArgumentException("scratchAlignmentBytes must be positive");
        }
        this.scratchAlignmentBytes = scratchAlignmentBytes;
        if (maxBuildsPerFrame <= 0) {
            throw new IllegalArgumentException("maxBuildsPerFrame must be positive");
        }
        if (maxTrianglesPerFrame <= 0L) {
            throw new IllegalArgumentException("maxTrianglesPerFrame must be positive");
        }
        if (maxAsyncBuildsInFlight <= 0) {
            throw new IllegalArgumentException("maxAsyncBuildsInFlight must be positive");
        }
        if (maxAsyncBuildSectionsInFlight <= 0) {
            throw new IllegalArgumentException("maxAsyncBuildSectionsInFlight must be positive");
        }
        if (maxAsyncBuildBytesInFlight <= 0L) {
            throw new IllegalArgumentException("maxAsyncBuildBytesInFlight must be positive");
        }
        if (maxPendingSections <= 0) {
            throw new IllegalArgumentException("maxPendingSections must be positive");
        }
        if (maxPendingBytes <= 0L) {
            throw new IllegalArgumentException("maxPendingBytes must be positive");
        }
        if (maxCachedSections <= 0) {
            throw new IllegalArgumentException("maxCachedSections must be positive");
        }
        if (maxCachedBytes <= 0L) {
            throw new IllegalArgumentException("maxCachedBytes must be positive");
        }
        this.maxBuildsPerFrame = maxBuildsPerFrame;
        this.maxTrianglesPerFrame = maxTrianglesPerFrame;
        this.configuredMaxAsyncBuildsInFlight = maxAsyncBuildsInFlight;
        this.effectiveMaxAsyncBuildsInFlight = effectiveSubmissionWindow(
                maxAsyncBuildsInFlight,
                commandContext.orderedQueueCount()
        );
        this.maxAsyncBuildSectionsInFlight = maxAsyncBuildSectionsInFlight;
        this.maxAsyncBuildBytesInFlight = maxAsyncBuildBytesInFlight;
        this.maxPendingSections = maxPendingSections;
        this.maxPendingBytes = maxPendingBytes;
        this.configuredMaxCachedSections = maxCachedSections;
        this.effectiveMaxCachedSections = maxCachedSections;
        this.maxCachedBytes = maxCachedBytes;
        this.adaptiveBuildBudget = new AdaptiveBuildBudget(
                maxBuildsPerFrame,
                maxTrianglesPerFrame,
                MIN_ADAPTIVE_BUILDS_PER_FRAME,
                Math.min(maxTrianglesPerFrame, MIN_ADAPTIVE_TRIANGLES_PER_FRAME),
                TARGET_BUILD_NANOS,
                HIGH_BUILD_NANOS
        );
        this.pendingBuilds = new RtPendingBlasBuildQueue(maxPendingSections, maxPendingBytes);
        this.warmupInstanceAdmission = new RtSectionInstanceAdmission(
                maxViewInstances,
                maxFarFieldInstances,
                viewInstanceRetentionMargin,
                true,
                true,
                true
        );
        this.activeInstanceAdmission = new RtSectionInstanceAdmission(
                maxViewInstances,
                maxFarFieldInstances,
                viewInstanceRetentionMargin,
                true,
                true,
                true
        );
        this.farFieldBlasCache = new RtFarFieldBlasCache(
                device,
                allocator,
                commandContext,
                scratchAlignmentBytes
        );
    }

    public synchronized void enqueue(
            Collection<SectionTriangleMesh> builtMeshes,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        LinkedHashMap<SectionKey, SectionTriangleMesh> meshesByKey = new LinkedHashMap<>();
        for (SectionTriangleMesh mesh : builtMeshes) {
            meshesByKey.put(mesh.key(), mesh);
        }
        enqueue(meshesByKey, removedSectionKeys, fullResyncRequested);
    }

    public synchronized void enqueue(
            Map<SectionKey, SectionTriangleMesh> builtMeshes,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        enqueue(builtMeshes, Map.of(), removedSectionKeys, fullResyncRequested);
    }

    public synchronized void enqueue(
            Map<SectionKey, SectionTriangleMesh> builtMeshes,
            Map<SectionKey, Long> contentRevisions,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        enqueue(builtMeshes, contentRevisions, Map.of(), removedSectionKeys, fullResyncRequested);
    }

    public synchronized void enqueue(
            Map<SectionKey, SectionTriangleMesh> builtMeshes,
            Map<SectionKey, Long> contentRevisions,
            Map<SectionKey, Integer> sourceFlags,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        boolean profileEnqueue = RtTakeoverTimeline.edgeLoggingEnabled();
        long enqueueStartNanos = profileEnqueue ? System.nanoTime() : 0L;
        long lifecycleNanos = 0L;
        long priorityNanos = 0L;
        long sourceBookkeepingNanos = 0L;
        long materialCompatibilityNanos = 0L;
        long queueAdmissionNanos = 0L;
        int materialOnlyUpdates = 0;
        int queuedGeometryUpdates = 0;
        Objects.requireNonNull(builtMeshes, "builtMeshes");
        Objects.requireNonNull(contentRevisions, "contentRevisions");
        Objects.requireNonNull(sourceFlags, "sourceFlags");
        Objects.requireNonNull(removedSectionKeys, "removedSectionKeys");
        if (!contentRevisions.isEmpty() && !contentRevisions.keySet().equals(builtMeshes.keySet())) {
            throw new IllegalArgumentException("section content revisions must exactly cover submitted meshes");
        }
        if (!builtMeshes.keySet().containsAll(sourceFlags.keySet())) {
            throw new IllegalArgumentException("section source flags require matching submitted meshes");
        }
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }

        long stageStartNanos = profileEnqueue ? System.nanoTime() : 0L;
        if (fullResyncRequested) {
            boolean hadResidentSections = !residentSectionKeys.isEmpty();
            boolean hadCompletedBlases = !sections.isEmpty();
            invalidatePendingAsyncBuilds();
            pendingBuilds.clear();
            buildPrioritySectionKeys = Set.of();
            farFieldBlasCache.clear(revisionSink());
            long safeAfterRevision = advanceResourceRevision();
            retireAllSections(safeAfterRevision);
            sections.clear();
            sectionTriangleCounts.clear();
            sectionBlasStorageBytes.clear();
            sectionMaterials.clear();
            sourceMeshMaterials.clear();
            if (!sectionSourceMeshes.isEmpty()) {
                sourceMeshMembershipRevision = Math.incrementExact(sourceMeshMembershipRevision);
            }
            sectionSourceMeshes.clear();
            deferredEmptySectionRemovals.clear();
            interactiveBuildPrioritySectionKeys.clear();
            residentSectionKeys.clear();
            sectionGeometryGenerations.clear();
            desiredSectionContentRevisions.clear();
            activeSectionContentRevisions.clear();
            desiredSectionSourceFlags.clear();
            firstFrontFlightRecorder.reset();
            sectionMaterialGenerations.clear();
            clearMaterialSlots();
            cachedTriangles = 0L;
            cachedBlasBytes = 0L;
            cachedSourceMeshBytes = 0L;
            if (hadResidentSections) {
                residentSectionMembershipRevision = Math.incrementExact(residentSectionMembershipRevision);
            }
            if (hadCompletedBlases) {
                completedBlasMembershipRevision = Math.incrementExact(completedBlasMembershipRevision);
            }
            fullResyncClears++;
            materialRevision++;
        } else {
            removeSections(removedSectionKeys);
        }
        if (profileEnqueue) {
            lifecycleNanos += System.nanoTime() - stageStartNanos;
            stageStartNanos = System.nanoTime();
        }

        buildPrioritySectionKeys = provisionalBuildPriorityKeys(
                !authoritativeForegroundSectionKeys.isEmpty(),
                buildPrioritySectionKeys,
                builtMeshes.keySet()
        );
        if (profileEnqueue) {
            priorityNanos += System.nanoTime() - stageStartNanos;
        }

        for (SectionTriangleMesh mesh : builtMeshes.values()) {
            if (profileEnqueue) {
                stageStartNanos = System.nanoTime();
            }
            SectionTriangleMesh previousSource = sectionSourceMeshes.get(mesh.key());
            Long contentRevision = contentRevisions.get(mesh.key());
            if (contentRevision != null) {
                desiredSectionContentRevisions.put(mesh.key(), contentRevision);
            } else if (!desiredSectionContentRevisions.containsKey(mesh.key())) {
                desiredSectionContentRevisions.put(mesh.key(), 0L);
            }
            int meshSourceFlags = sourceFlags.getOrDefault(mesh.key(), 0);
            desiredSectionSourceFlags.put(mesh.key(), meshSourceFlags);
            if (interactiveTopologySource(meshSourceFlags)) {
                interactiveBuildPrioritySectionKeys.add(mesh.key());
            }
            firstFrontFlightRecorder.record(
                    "cpuGeneration",
                    mesh.key(),
                    -1L,
                    desiredSectionContentRevisions.getOrDefault(mesh.key(), 0L),
                    activeSectionContentRevisions.getOrDefault(mesh.key(), -1L),
                    desiredSectionSourceFlags.getOrDefault(mesh.key(), 0),
                    sections.containsKey(mesh.key()),
                    previousSource != null && baseGeometryMatches(previousSource, mesh),
                    false
            );
            RtFirstFrontCausalityRecorder.recordSection(
                    "blasCpuGeneration",
                    mesh.key(),
                    desiredSectionContentRevisions.getOrDefault(mesh.key(), 0L),
                    "triangles=" + mesh.triangleCount()
            );
            RtSceneCausalityRecorder.recordSection(
                    RtSceneCausalityRecorder.BLAS_GENERATION,
                    mesh.key(),
                    desiredSectionContentRevisions.getOrDefault(mesh.key(), 0L),
                    -1L,
                    mesh.triangleCount(),
                    desiredSectionSourceFlags.getOrDefault(mesh.key(), 0)
            );
            SectionLifecycleFlightRecorder.record(
                    SectionLifecycleFlightRecorder.STAGE_BLAS_ENQUEUE,
                    SectionLifecycleFlightRecorder.SOURCE_UNKNOWN,
                    SectionLifecycleFlightRecorder.OUTCOME_ACCEPTED,
                    mesh.key(), 0, -1L,
                    desiredSectionContentRevisions.getOrDefault(mesh.key(), 0L),
                    activeSectionContentRevisions.getOrDefault(mesh.key(), -1L),
                    desiredSectionSourceFlags.getOrDefault(mesh.key(), 0),
                    pendingBuilds.size(), mesh.triangleCount()
            );
            if (profileEnqueue) {
                sourceBookkeepingNanos += System.nanoTime() - stageStartNanos;
                stageStartNanos = System.nanoTime();
            }
            if (updateMaterialForCompatibleResidentGeometry(mesh)) {
                materialOnlyUpdates++;
                if (profileEnqueue) {
                    materialCompatibilityNanos += System.nanoTime() - stageStartNanos;
                }
                continue;
            }
            if (profileEnqueue) {
                materialCompatibilityNanos += System.nanoTime() - stageStartNanos;
                stageStartNanos = System.nanoTime();
            }
            enqueueOrRemoveEmptyMesh(mesh);
            queuedGeometryUpdates++;
            if (profileEnqueue) {
                queueAdmissionNanos += System.nanoTime() - stageStartNanos;
            }
        }

        trimSourceMeshesUntilWithinBudget(null);

        if (fullResyncRequested || !builtMeshes.isEmpty() || !removedSectionKeys.isEmpty()) {
            appliedBatches++;
        }
        if (profileEnqueue) {
            enqueueTiming.record(
                    System.nanoTime() - enqueueStartNanos,
                    lifecycleNanos,
                    priorityNanos,
                    sourceBookkeepingNanos,
                    materialCompatibilityNanos,
                    queueAdmissionNanos,
                    builtMeshes.size(),
                    removedSectionKeys.size(),
                    materialOnlyUpdates,
                    queuedGeometryUpdates,
                    fullResyncRequested
            );
        }
    }

    public synchronized void acceptViewState(RendererViewState nextViewState) {
        acceptViewState(nextViewState, Set.of());
    }

    public synchronized void acceptViewState(
            RendererViewState nextViewState,
            Set<SectionKey> nextRetainedPresentationSectionKeys
    ) {
        Objects.requireNonNull(nextViewState, "nextViewState");
        Set<SectionKey> immutableRetainedPresentationSectionKeys = Set.copyOf(Objects.requireNonNull(
                nextRetainedPresentationSectionKeys,
                "nextRetainedPresentationSectionKeys"
        ));
        if (viewState.equals(nextViewState)
                && retainedPresentationSectionKeys.equals(immutableRetainedPresentationSectionKeys)) {
            return;
        }
        boolean retainedPresentationChanged = !retainedPresentationSectionKeys.equals(
                immutableRetainedPresentationSectionKeys
        );
        boolean admissionInputsChanged = !sameAdmissionInputs(viewState, nextViewState);
        viewState = nextViewState;
        retainedPresentationSectionKeys = immutableRetainedPresentationSectionKeys;
        releaseUnretainedEmptySections();
        if (!admissionInputsChanged && !retainedPresentationChanged) {
            return;
        }
        Set<SectionKey> nextAuthoritativeForegroundSectionKeys = nextViewState.authoritative()
                ? Collections.unmodifiableSet(new LinkedHashSet<>(nextViewState.visibleSectionKeys()))
                : Set.of();
        if (!authoritativeForegroundSectionKeys.equals(nextAuthoritativeForegroundSectionKeys)) {
            authoritativeForegroundMembershipRevision = Math.incrementExact(
                    authoritativeForegroundMembershipRevision
            );
        }
        authoritativeForegroundSectionKeys = nextAuthoritativeForegroundSectionKeys;
        for (SectionKey key : authoritativeForegroundSectionKeys) {
            firstFrontFlightRecorder.record(
                    "viewAuthority",
                    key,
                    nextViewState.revision(),
                    desiredSectionContentRevisions.getOrDefault(key, -1L),
                    activeSectionContentRevisions.getOrDefault(key, -1L),
                    desiredSectionSourceFlags.getOrDefault(key, 0),
                    sections.containsKey(key),
                    sectionSourceMeshes.containsKey(key),
                    false
            );
        }
        buildPrioritySectionKeys = authoritativeForegroundSectionKeys;
        if (!buildPrioritySectionKeys.isEmpty()) {
            for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
                int matchingSections = recording.activePreferredSectionCount(buildPrioritySectionKeys);
                recording.recordViewClassification(
                        nextViewState.revision(),
                        buildPrioritySectionKeys,
                        matchingSections
                );
                if (matchingSections > 0) {
                    recording.boostPriority(asyncBuildSubmissionExecutor);
                }
            }
            for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
                if (pending.activePreferredSectionCount(buildPrioritySectionKeys) > 0) {
                    pending.boostPriority();
                }
            }
        }
        if (nextViewState.authoritative()) {
            /*
             * Minecraft's authoritative frustum may legitimately exceed the
             * configured warm-start queue size at a 32-chunk view distance.
             * UE5 allocators grow persistent spans to their observed high-water
             * mark instead of repeatedly evicting live dirty primitives at a
             * fixed capacity cliff. Match that behavior here: section count
             * grows monotonically with the active view, while maxPendingBytes
             * remains the independent hard memory bound.
             */
            pendingBuilds.ensureSectionCapacity(nextViewState.visibleSectionKeys().size());
            effectiveMaxCachedSections = grownPersistentSectionCapacity(
                    effectiveMaxCachedSections,
                    nextViewState.visibleSectionKeys().size()
            );
        }
        if (nextViewState.authoritative() && !sectionSourceMeshes.isEmpty()) {
            warmupPlanInvocations++;
            RtSectionInstanceAdmission.Admission desiredAdmission = warmupInstanceAdmission.plan(
                    nextViewState,
                    sectionSourceMeshes.keySet(),
                    sectionSourceMeshes.keySet(),
                    residentSectionMembershipRevision,
                    residentSectionMembershipRevision
            );
            for (SectionKey key : desiredAdmission.baseSections()) {
                if (!sections.containsKey(key)) {
                    SectionTriangleMesh sourceMesh = sectionSourceMeshes.get(key);
                    if (sourceMesh != null) {
                        pendingBuildOwnership.enqueueIfUnowned(sourceMesh, pendingBuilds);
                    }
                }
            }
        }
        cachedRendererViewRevision = -1L;
    }

    public synchronized void processFrameBudget() {
        processFrameBudget(Long.MAX_VALUE, false);
    }

    public synchronized void processFrameBudget(long maxElapsedNanos) {
        processFrameBudget(maxElapsedNanos, false);
    }

    public synchronized void processFrameBudget(long maxElapsedNanos, boolean firstWorldFrontPending) {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }
        if (maxElapsedNanos <= 0L) {
            throw new IllegalArgumentException("maxElapsedNanos must be positive");
        }

        long passStartNanos = System.nanoTime();
        long stageStartNanos = passStartNanos;
        pollPendingAsyncRecordings(passStartNanos, maxElapsedNanos, firstWorldFrontPending);
        frameBudgetTiming.recordingPollMicros += elapsedMicros(stageStartNanos);
        stageStartNanos = System.nanoTime();
        pollPendingAsyncBuilds(passStartNanos, maxElapsedNanos, firstWorldFrontPending);
        frameBudgetTiming.gpuPollApplyMicros += elapsedMicros(stageStartNanos);

        stageStartNanos = System.nanoTime();
        boolean foregroundCoverageIncomplete = hasIncompleteForegroundCoverage();
        AdaptiveBuildBudget.Limits limits = foregroundBootstrapLimits(
                adaptiveBuildBudget.currentLimits(),
                maxBuildsPerFrame,
                maxTrianglesPerFrame,
                foregroundCoverageIncomplete
        );
        frameBudgetTiming.coverageLimitsMicros += elapsedMicros(stageStartNanos);
        int submittedInPass = 0;
        long trianglesSubmittedInPass = 0L;
        while (!pendingBuilds.isEmpty()
                && submittedInPass < limits.maxBuilds()
                && withinFrameBudget(passStartNanos, maxElapsedNanos, submittedInPass)) {
            boolean foregroundPending = hasPendingForegroundBuilds();
            stageStartNanos = System.nanoTime();
            if (!asyncBuildCapacityAvailable(foregroundPending)) {
                frameBudgetTiming.capacityMicros += elapsedMicros(stageStartNanos);
                if (!foregroundPending) {
                    backgroundBuildReservationDeferrals++;
                }
                break;
            }
            frameBudgetTiming.capacityMicros += elapsedMicros(stageStartNanos);
            stageStartNanos = System.nanoTime();
            List<SectionTriangleMesh> buildBatch = drainBuildBatch(
                    limits,
                    submittedInPass,
                    trianglesSubmittedInPass,
                    buildPrioritySectionKeys
            );
            frameBudgetTiming.drainMicros += elapsedMicros(stageStartNanos);
            if (buildBatch.isEmpty()) {
                break;
            }
            stageStartNanos = System.nanoTime();
            List<SectionTriangleMesh> submittedMeshes = submitAsyncBuildBatch(buildBatch, foregroundPending);
            frameBudgetTiming.recordingEnqueueMicros += elapsedMicros(stageStartNanos);
            submittedInPass += submittedMeshes.size();
            for (SectionTriangleMesh mesh : submittedMeshes) {
                trianglesSubmittedInPass += mesh.triangleCount();
            }
        }
        stageStartNanos = System.nanoTime();
        if (submittedInPass == 0 && pendingAsyncBuilds.isEmpty()) {
            adaptiveBuildBudget.recordIdle(hasAnyPendingSectionBuilds());
        }

        if (submittedInPass > 0) {
            buildPasses++;
        }
        if (!pendingBuilds.isEmpty() && !asyncBuildCapacityAvailable(hasPendingForegroundBuilds())) {
            asyncBuildBlockedPasses++;
        }
        if (!pendingBuilds.isEmpty()) {
            budgetLimitedPasses++;
        }
        frameBudgetTiming.bookkeepingMicros += elapsedMicros(stageStartNanos);

        long elapsedNanos = System.nanoTime() - passStartNanos;
        if (shouldProcessFarFieldBuilds(
                maxElapsedNanos,
                elapsedNanos,
                hasAnyPendingSectionBuilds()
        )) {
            stageStartNanos = System.nanoTime();
            /*
             * Exact BLAS completion above intentionally releases its Java source
             * mesh. Refresh admission before consuming the FarField queue so a
             * section promoted to persistent Base ownership cannot remain in a
             * stale proxy cell that still expects the released source. The later
             * TLAS snapshot observes the same cached ActiveView instance, so this
             * advances ordering without adding a second rebuild.
            */
            activeViewSnapshot();
            long farFieldElapsedNanos = System.nanoTime() - passStartNanos;
            long farFieldBudgetNanos = maxElapsedNanos == Long.MAX_VALUE
                    ? Long.MAX_VALUE
                    : maxElapsedNanos - farFieldElapsedNanos;
            if (farFieldBudgetNanos > 0L) {
                farFieldBlasCache.processFrameBudget(
                        sectionSourceMeshes,
                        revisionSink(),
                        farFieldBudgetNanos
                );
            }
            frameBudgetTiming.farFieldMicros += elapsedMicros(stageStartNanos);
        }
        frameBudgetTiming.totalMicros += elapsedMicros(passStartNanos);
        frameBudgetTiming.passes++;
        frameBudgetTiming.maybeLog();
    }

    private static long elapsedMicros(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000L;
    }

    public static boolean shouldProcessFarFieldBuilds(
            long maxElapsedNanos,
            long elapsedNanos,
            boolean foregroundBuildsPending
    ) {
        if (maxElapsedNanos <= 0L || elapsedNanos < 0L) {
            throw new IllegalArgumentException("frame budget must be positive and elapsed time must not be negative");
        }
        return !foregroundBuildsPending
                && (maxElapsedNanos == Long.MAX_VALUE || elapsedNanos < maxElapsedNanos);
    }

    private static boolean withinFrameBudget(long passStartNanos, long maxElapsedNanos, int submittedInPass) {
        /*
         * Always allow one tiny submission attempt so an already prepared queue
         * can make forward progress. After that, honour the caller's foreground
         * budget instead of turning camera movement into a render-thread build
         * pump.
         */
        return submittedInPass == 0 || System.nanoTime() - passStartNanos < maxElapsedNanos;
    }

    public synchronized String summary(String name) {
        /*
         * Diagnostics observe the last renderer-owned publication. They must
         * never trigger admission, FarField reconciliation, sorting, or scene
         * revision changes merely because a log line was requested.
         */
        ActiveViewSnapshot activeView = cachedActiveView;
        return name
                + "{cachedSections=" + sections.size()
                + ", activeViewSections=" + activeView.coveredSectionKeys().size()
                + ", activeBaseInstances=" + activeView.baseEntries().size()
                + ", activeFarFieldInstances=" + activeView.farFieldCells().size()
                + ", uncoveredViewSections=" + activeView.uncoveredSections()
                + ", requestedViewSections=" + viewState.visibleSectionKeys().size()
                + ", authoritativeView=" + viewState.authoritative()
                + ", viewRevision=" + viewState.revision()
                + ", sceneRevision=" + sceneRevision
                + ", persistentTlasInput={hits=" + tlasBuildInputCacheHits
                + ", misses=" + tlasBuildInputCacheMisses
                + ", cached=" + (cachedTlasBuildInput != null)
                + ", textureRevision=" + cachedTlasBuildInputTextureRevision
                + ", missReasons={cold=" + tlasBuildInputColdMisses
                + ",activeView=" + tlasBuildInputActiveViewMisses
                + ",scene=" + tlasBuildInputSceneMisses
                + ",geometry=" + tlasBuildInputGeometryMisses
                + ",material=" + tlasBuildInputMaterialMisses
                + ",texture=" + tlasBuildInputTextureMisses
                + ",pendingBuilds=" + tlasBuildInputPendingBuildMisses
                + ",pendingTriangles=" + tlasBuildInputPendingTriangleMisses
                + ",cachedTriangles=" + tlasBuildInputCachedTriangleMisses + "}}"
                + ", pendingSections=" + pendingBuilds.size()
                + ", authoritativeForegroundSections=" + authoritativeForegroundSectionKeys.size()
                + ", buildPrioritySections=" + buildPrioritySectionKeys.size()
                + ", pendingForegroundSections=" + pendingBuilds.preferredCount(buildPrioritySectionKeys)
                + ", pendingAsyncBuildBatches=" + pendingAsyncBuilds.size()
                + ", pendingAsyncBuildRecordings=" + pendingAsyncRecordings.size()
                + ", pendingAsyncBuildSections=" + pendingAsyncSectionBuildCount()
                + ", pendingForegroundAsyncSections=" + pendingAsyncForegroundSectionCount()
                + ", pendingAsyncBuildTriangles=" + pendingAsyncTriangleBuildCount()
                + ", pendingAsyncRetainedSections=" + pendingAsyncRetainedSectionCount()
                + ", pendingAsyncRetainedBytes=" + pendingAsyncRetainedBuildBytes()
                + ", appliedBatches=" + appliedBatches
                + ", buildPasses=" + buildPasses
                + ", budgetLimitedPasses=" + budgetLimitedPasses
                + ", asyncBuildSubmissions=" + asyncBuildSubmissions
                + ", asyncBuildWorkerStarts=" + asyncBuildWorkerStarts
                + ", asyncBuildWorkerCompletions=" + asyncBuildWorkerCompletions
                + ", asyncBuildWorkerFailures=" + asyncBuildWorkerFailures
                + ", asyncBuildCompletions=" + asyncBuildCompletions
                + ", asyncBuildPollsNotReady=" + asyncBuildPollsNotReady
                + ", asyncBuildResultDiscards=" + asyncBuildResultDiscards
                + ", asyncBuildCloseWaits=" + asyncBuildCloseWaits
                + ", asyncBuildBlockedPasses=" + asyncBuildBlockedPasses
                + ", foregroundPriorityBuilds=" + foregroundPriorityBuilds
                + ", backgroundBuildReservationDeferrals=" + backgroundBuildReservationDeferrals
                + ", backgroundQueueHeadDeferrals=" + backgroundQueueHeadDeferrals
                + ", builtSections=" + builtSections
                + ", removedSections=" + removedSections
                + ", emptyMeshes=" + emptyMeshes
                + ", deferredEmptySectionRemovals=" + deferredEmptySectionRemovals.size()
                + ", interactivePrioritySections=" + interactiveBuildPrioritySectionKeys.size()
                + ", cachedTriangles=" + cachedTriangles
                + ", cachedBlasBytes=" + cachedBlasBytes
                + ", cachedSourceMeshBytes=" + cachedSourceMeshBytes
                + ", materialSlots=" + materialState.slotCount()
                + ", activeMaterialSlots=" + materialState.activeSlotCount()
                + ", freeMaterialSlots=" + materialState.freeSlotCount()
                + ", reusedMaterialSlots=" + materialState.reusedSlotAllocations()
                + ", materialFaceCapacity=" + materialState.faceCapacity()
                + ", materialFaceFreeRanges=" + materialState.freeFaceRangeCount()
                + ", materialFaceFreeCapacity=" + materialState.freeFaceCapacity()
                + ", reusedMaterialFaceRanges=" + materialState.reusedFaceRangeAllocations()
                + ", movedMaterialFaceRanges=" + materialState.movedFaceRangeAllocations()
                + ", tailExtendedMaterialFaceRanges=" + materialState.tailExtendedFaceRangeAllocations()
                + ", peakCachedBlasBytes=" + peakCachedBlasBytes
                + ", cachedOverBudget=" + cachedResourcesOverBudget()
                + ", evictedCachedSections=" + evictedCachedSections
                + ", pendingTriangles=" + pendingSectionBuildTriangles()
                + ", pendingBytes=" + pendingSectionBuildBytes()
                + ", totalTrianglesBuilt=" + totalTrianglesBuilt
                + ", retiredSectionBlases=" + retiredSectionBlases.size()
                + ", retiredSectionBlasesClosed=" + retiredSectionBlasesClosed
                + ", retiredSectionBlasBytes=" + retiredSectionBlasBytes
                + ", peakRetiredSectionBlasBytes=" + peakRetiredSectionBlasBytes
                + ", lastBuildBatchSections=" + lastBuildBatchSections
                + ", lastBuildBatchTriangles=" + lastBuildBatchTriangles
                + ", lastBuildBatchMillis=" + lastBuildBatchMillis
                + ", maxBuildBatchMillis=" + maxBuildBatchMillis
                + ", totalBuildBatchMillis=" + totalBuildBatchMillis
                + ", lastAsyncBuildLatencyMillis=" + lastAsyncBuildLatencyMillis
                + ", maxAsyncBuildLatencyMillis=" + maxAsyncBuildLatencyMillis
                + ", totalAsyncBuildLatencyMillis=" + totalAsyncBuildLatencyMillis
                + ", lastAsyncWorkerSequence=" + lastAsyncWorkerSequence
                + ", lastAsyncWorkerSections=" + lastAsyncWorkerSections
                + ", lastAsyncWorkerTriangles=" + lastAsyncWorkerTriangles
                + ", lastAsyncWorkerSubmitMillis=" + lastAsyncWorkerSubmitMillis
                + ", maxAsyncWorkerSubmitMillis=" + maxAsyncWorkerSubmitMillis
                + ", totalAsyncWorkerSubmitMillis=" + totalAsyncWorkerSubmitMillis
                + ", asyncWorkerSubmissionMode=recordAndImmediateQueueSubmit"
                + ", geometryRevision=" + geometryRevision
                + ", materialRevision=" + materialRevision
                + ", enqueuedSections=" + pendingBuilds.enqueuedSections()
                + ", replacedPendingSections=" + pendingBuilds.replacedSections()
                + ", cancelledPendingSections=" + pendingBuilds.cancelledSections()
                + ", evictedPendingSections=" + pendingBuilds.evictedSections()
                + ", maxBuildsPerFrame=" + maxBuildsPerFrame
                + ", maxTrianglesPerFrame=" + maxTrianglesPerFrame
                + ", configuredMaxAsyncBuildsInFlight=" + configuredMaxAsyncBuildsInFlight
                + ", effectiveMaxAsyncBuildsInFlight=" + effectiveMaxAsyncBuildsInFlight
                + ", maxAsyncBuildSectionsInFlight=" + maxAsyncBuildSectionsInFlight
                + ", maxAsyncBuildBytesInFlight=" + maxAsyncBuildBytesInFlight
                + ", foregroundSubmissionLimits=adaptiveFrameBudget"
                + ", adaptiveMaxBuildsPerFrame=" + adaptiveBuildBudget.currentLimits().maxBuilds()
                + ", adaptiveMaxTrianglesPerFrame=" + adaptiveBuildBudget.currentLimits().maxTriangles()
                + ", configuredMaxPendingSections=" + maxPendingSections
                + ", effectiveMaxPendingSections=" + pendingBuilds.sectionCapacity()
                + ", maxPendingBytes=" + maxPendingBytes
                + ", configuredMaxCachedSections=" + configuredMaxCachedSections
                + ", effectiveMaxCachedSections=" + effectiveMaxCachedSections
                + ", maxCachedBytes=" + maxCachedBytes
                + ", maxCachedSourceMeshBytes=" + maxCachedSourceMeshBytes
                + ", fullResyncClears=" + fullResyncClears
                + ", " + farFieldBlasCache.summary()
                + "}";
    }

    public synchronized RtCore.NativeTerrainOwnership terrainOwnership(
            Set<SectionKey> boundSectionKeys,
            long boundWorldRevision
    ) {
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        if (boundWorldRevision < -1L) {
            throw new IllegalArgumentException("bound world revision must be -1 or non-negative");
        }
        long queuedMembershipRevision = pendingBuilds.membershipRevision();
        if (terrainOwnershipCache.isCurrent(
                sourceMeshMembershipRevision,
                queuedMembershipRevision,
                recordingMembershipRevision,
                gpuInFlightMembershipRevision,
                completedBlasMembershipRevision,
                boundWorldRevision,
                authoritativeForegroundMembershipRevision
        )) {
            return terrainOwnershipCache.snapshot();
        }
        Set<SectionKey> recordingKeys = new HashSet<>();
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            recording.addActiveKeysTo(recordingKeys);
        }
        Set<SectionKey> gpuInFlightKeys = new HashSet<>();
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            pending.addActiveKeysTo(gpuInFlightKeys);
        }
        RtCore.NativeTerrainOwnership snapshot = new RtCore.NativeTerrainOwnership(
                sectionSourceMeshes.keySet(),
                pendingBuilds.snapshotKeys(),
                recordingKeys,
                gpuInFlightKeys,
                sections.keySet(),
                boundSectionKeys,
                authoritativeForegroundSectionKeys
        );
        terrainOwnershipCache.publish(
                snapshot,
                sourceMeshMembershipRevision,
                queuedMembershipRevision,
                recordingMembershipRevision,
                gpuInFlightMembershipRevision,
                completedBlasMembershipRevision,
                boundWorldRevision,
                authoritativeForegroundMembershipRevision
        );
        return snapshot;
    }

    public synchronized void releaseRetiredBlasesThrough(
            long protectedResourceRevision,
            long protectedSceneRevision
    ) {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }
        closeRetiredBlasesThrough(protectedResourceRevision);
        farFieldBlasCache.releaseRetiredBlasesThrough(
                protectedResourceRevision,
                protectedSceneRevision
        );
    }

    synchronized TlasBuildInput snapshotTlasBuildInput() {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }

        tlasBuildInputCalls++;
        ActiveViewSnapshot activeView = activeViewSnapshot();
        int pendingBuildCount = Math.addExact(
                pendingSectionBuildCount(),
                farFieldBlasCache.pendingDesiredBuilds()
        );
        int pendingBuilds = Math.addExact(pendingBuildCount, activeView.uncoveredSections());
        long pendingTriangles = pendingSectionBuildTriangles();
        long totalCachedTriangles = Math.addExact(cachedTriangles, farFieldBlasCache.activeTriangles());
        // Cache validation needs only the monotonic catalog revision. Taking a full
        // snapshot here copies every texture pixel array and turns stable TLAS input
        // checks into a whole-catalog allocation path.
        long textureRevision = RtTextureCatalog.revision();
        int cacheMissMask = tlasBuildInputMissMask(
                cachedTlasBuildInput,
                cachedTlasBuildInputView,
                activeView,
                cachedTlasBuildInputSceneRevision,
                sceneRevision,
                cachedTlasBuildInputGeometryRevision,
                geometryRevision,
                cachedTlasBuildInputMaterialRevision,
                materialRevision,
                cachedTlasBuildInputTextureRevision,
                textureRevision,
                cachedTlasBuildInputPendingBuilds,
                pendingBuilds,
                cachedTlasBuildInputPendingTriangles,
                pendingTriangles,
                cachedTlasBuildInputCachedTriangles,
                totalCachedTriangles
        );
        if (cacheMissMask == 0) {
            tlasBuildInputCacheHits++;
            return cachedTlasBuildInput;
        }
        tlasBuildInputCacheMisses++;
        recordTlasBuildInputCacheMiss(cacheMissMask);
        List<RtAccelerationStructure.TlasInstance> instances = activeView.instances();
        for (Map.Entry<SectionKey, RtAccelerationStructure> entry : activeView.baseEntries()) {
            RtSceneMaterialTable.SectionMaterial material = sectionMaterials.get(entry.getKey());
            if (material == null) {
                throw new IllegalStateException("missing RT section material for " + entry.getKey());
            }
        }
        int instanceLayoutHash = activeView.instanceLayoutHash();
        RtSceneMaterialTable.Snapshot previousComposedMaterialSnapshot = materialComposer.current();
        RtSceneMaterialTable.Snapshot baseMaterialSnapshot = materialState.snapshot(materialRevision, instanceLayoutHash);
        RtSceneMaterialTable.Snapshot farFieldMaterialSnapshot = farFieldBlasCache.materialSnapshot(materialRevision);
        RtSceneMaterialTable.Snapshot materialSnapshot = materialComposer.compose(
                baseMaterialSnapshot,
                farFieldMaterialSnapshot,
                materialRevision,
                instanceLayoutHash
        );
        if (!materialSnapshot.signature().equals(previousComposedMaterialSnapshot.signature())) {
            logMaterialSnapshot("sectionBlas", materialSnapshot);
        }

        TlasBuildInput input = new TlasBuildInput(
                sceneRevision,
                geometryRevision,
                materialRevision,
                viewState,
                activeView.coveredSectionKeys(),
                sectionContentRevisions(activeView),
                instances,
                materialSnapshot,
                pendingBuilds,
                pendingTriangles,
                totalCachedTriangles,
                activeView.baseEntries().size(),
                activeView.farFieldCells().size(),
                activeView.uncoveredSections()
        );
        cachedTlasBuildInput = input;
        cachedTlasBuildInputView = activeView;
        cachedTlasBuildInputSceneRevision = sceneRevision;
        cachedTlasBuildInputGeometryRevision = geometryRevision;
        cachedTlasBuildInputMaterialRevision = materialRevision;
        cachedTlasBuildInputTextureRevision = textureRevision;
        cachedTlasBuildInputPendingBuilds = pendingBuilds;
        cachedTlasBuildInputPendingTriangles = pendingTriangles;
        cachedTlasBuildInputCachedTriangles = totalCachedTriangles;
        return input;
    }

    public static boolean tlasBuildInputCurrent(
            TlasBuildInput cachedInput,
            Object cachedView,
            Object currentView,
            long cachedSceneRevision,
            long sceneRevision,
            long cachedGeometryRevision,
            long geometryRevision,
            long cachedMaterialRevision,
            long materialRevision,
            long cachedTextureRevision,
            long textureRevision,
            int cachedPendingBuilds,
            int pendingBuilds,
            long cachedPendingTriangles,
            long pendingTriangles,
            long cachedTriangles,
            long currentCachedTriangles
    ) {
        return tlasBuildInputMissMask(
                cachedInput,
                cachedView,
                currentView,
                cachedSceneRevision,
                sceneRevision,
                cachedGeometryRevision,
                geometryRevision,
                cachedMaterialRevision,
                materialRevision,
                cachedTextureRevision,
                textureRevision,
                cachedPendingBuilds,
                pendingBuilds,
                cachedPendingTriangles,
                pendingTriangles,
                cachedTriangles,
                currentCachedTriangles
        ) == 0;
    }

    /**
     * Produces a zero-allocation audit of every field which invalidated the
     * persistent input. A miss remains conservative: callers rebuild the
     * complete immutable input whenever any bit is set.
     */
    public static int tlasBuildInputMissMask(
            TlasBuildInput cachedInput,
            Object cachedView,
            Object currentView,
            long cachedSceneRevision,
            long sceneRevision,
            long cachedGeometryRevision,
            long geometryRevision,
            long cachedMaterialRevision,
            long materialRevision,
            long cachedTextureRevision,
            long textureRevision,
            int cachedPendingBuilds,
            int pendingBuilds,
            long cachedPendingTriangles,
            long pendingTriangles,
            long cachedTriangles,
            long currentCachedTriangles
    ) {
        if (cachedInput == null) {
            return TLAS_INPUT_MISS_COLD;
        }
        int mask = 0;
        if (cachedView != currentView) {
            mask |= TLAS_INPUT_MISS_ACTIVE_VIEW;
        }
        if (cachedSceneRevision != sceneRevision) {
            mask |= TLAS_INPUT_MISS_SCENE;
        }
        if (cachedGeometryRevision != geometryRevision) {
            mask |= TLAS_INPUT_MISS_GEOMETRY;
        }
        if (cachedMaterialRevision != materialRevision) {
            mask |= TLAS_INPUT_MISS_MATERIAL;
        }
        if (cachedTextureRevision != textureRevision) {
            mask |= TLAS_INPUT_MISS_TEXTURE;
        }
        if (cachedPendingBuilds != pendingBuilds) {
            mask |= TLAS_INPUT_MISS_PENDING_BUILDS;
        }
        if (cachedPendingTriangles != pendingTriangles) {
            mask |= TLAS_INPUT_MISS_PENDING_TRIANGLES;
        }
        if (cachedTriangles != currentCachedTriangles) {
            mask |= TLAS_INPUT_MISS_CACHED_TRIANGLES;
        }
        return mask;
    }

    private void recordTlasBuildInputCacheMiss(int mask) {
        if ((mask & TLAS_INPUT_MISS_COLD) != 0) {
            tlasBuildInputColdMisses++;
        }
        if ((mask & TLAS_INPUT_MISS_ACTIVE_VIEW) != 0) {
            tlasBuildInputActiveViewMisses++;
        }
        if ((mask & TLAS_INPUT_MISS_SCENE) != 0) {
            tlasBuildInputSceneMisses++;
        }
        if ((mask & TLAS_INPUT_MISS_GEOMETRY) != 0) {
            tlasBuildInputGeometryMisses++;
        }
        if ((mask & TLAS_INPUT_MISS_MATERIAL) != 0) {
            tlasBuildInputMaterialMisses++;
        }
        if ((mask & TLAS_INPUT_MISS_TEXTURE) != 0) {
            tlasBuildInputTextureMisses++;
        }
        if ((mask & TLAS_INPUT_MISS_PENDING_BUILDS) != 0) {
            tlasBuildInputPendingBuildMisses++;
        }
        if ((mask & TLAS_INPUT_MISS_PENDING_TRIANGLES) != 0) {
            tlasBuildInputPendingTriangleMisses++;
        }
        if ((mask & TLAS_INPUT_MISS_CACHED_TRIANGLES) != 0) {
            tlasBuildInputCachedTriangleMisses++;
        }
    }

    private Map<SectionKey, Long> sectionContentRevisions(ActiveViewSnapshot activeView) {
        if (sectionContentRevisionSnapshotCurrent(
                cachedContentRevisionView,
                activeView,
                cachedContentRevisionSceneRevision,
                sceneRevision,
                cachedContentRevisionGeometryRevision,
                geometryRevision,
                cachedContentRevisionMaterialRevision,
                materialRevision
        )) {
            return cachedActiveSectionContentRevisions;
        }
        Map<SectionKey, Long> revisions = new LinkedHashMap<>();
        for (SectionKey key : activeView.coveredSectionKeys()) {
            Long revision = activeSectionContentRevisions.get(key);
            if (revision == null) {
                throw new IllegalStateException("active RT section is missing its content revision: " + key);
            }
            revisions.put(key, revision);
        }
        Map<SectionKey, Long> snapshot = Map.copyOf(revisions);
        cachedContentRevisionView = activeView;
        cachedContentRevisionSceneRevision = sceneRevision;
        cachedContentRevisionGeometryRevision = geometryRevision;
        cachedContentRevisionMaterialRevision = materialRevision;
        cachedActiveSectionContentRevisions = snapshot;
        return snapshot;
    }

    public static boolean sectionContentRevisionSnapshotCurrent(
            Object cachedView,
            Object currentView,
            long cachedSceneRevision,
            long sceneRevision,
            long cachedGeometryRevision,
            long geometryRevision,
            long cachedMaterialRevision,
            long materialRevision
    ) {
        return cachedView == currentView
                && cachedSceneRevision == sceneRevision
                && cachedGeometryRevision == geometryRevision
                && cachedMaterialRevision == materialRevision;
    }

    synchronized long sceneRevision() {
        return sceneRevision;
    }

    private ActiveViewSnapshot activeViewSnapshot() {
        RendererViewState admissionView = physicalAdmissionView(viewState, retainedPresentationSectionKeys);
        boolean admissionRequiresView = activeInstanceAdmission.viewAffectsAdmission(
                admissionView,
                residentSectionKeys,
                sections.keySet()
        );
        boolean geometryChanged = cachedActiveViewGeometryRevision != geometryRevision;
        boolean materialChanged = cachedActiveViewMaterialRevision != materialRevision;
        boolean admissionInputsChanged = cachedRendererViewRevision < 0L
                || (admissionRequiresView || cachedAdmissionRequiresView)
                && !sameAdmissionInputs(cachedAdmissionViewState, viewState);
        ActiveViewRefresh refresh = activeViewRefresh(
                cachedActiveViewGeometryRevision,
                geometryRevision,
                cachedActiveViewMaterialRevision,
                materialRevision,
                admissionInputsChanged
        );
        if (refresh == ActiveViewRefresh.HIT) {
            activeViewCacheHits++;
            maybeLogActiveViewWindow();
            return cachedActiveView;
        }
        if (refresh == ActiveViewRefresh.MATERIAL_ONLY) {
            long stageStartNanos = System.nanoTime();
            farFieldBlasCache.reconcile(
                    cachedActiveView.admittedFarFieldCells(),
                    sectionSourceMeshes,
                    sectionGeometryGenerations,
                    sectionMaterialGenerations,
                    revisionSink()
            );
            activeViewFarFieldMicros += (System.nanoTime() - stageStartNanos) / 1_000L;
            cachedActiveViewMaterialRevision = materialRevision;
            cachedActiveView = cachedActiveView.withTlasInstances(tlasInstancesForActiveView(
                    cachedActiveView.baseEntries(),
                    cachedActiveView.farFieldCells(),
                    activeInstanceIdentities,
                    cachedActiveView.coveredSectionKeys()
            ));
            activeViewMaterialInvalidations++;
            maybeLogActiveViewWindow();
            return cachedActiveView;
        }
        activeViewRebuilds++;
        if (geometryChanged) {
            activeViewGeometryInvalidations++;
        }
        if (materialChanged) {
            activeViewMaterialInvalidations++;
        }
        if (admissionInputsChanged) {
            activeViewRendererViewInvalidations++;
        }
        long stageStartNanos = System.nanoTime();
        RtSectionInstanceAdmission.Admission admission = activeInstanceAdmission.plan(
                admissionView,
                residentSectionKeys,
                sections.keySet(),
                residentSectionMembershipRevision,
                completedBlasMembershipRevision
        );
        activeViewAdmissionMicros += (System.nanoTime() - stageStartNanos) / 1_000L;
        stageStartNanos = System.nanoTime();
        farFieldBlasCache.reconcile(
                admission.farFieldCells(),
                sectionSourceMeshes,
                sectionGeometryGenerations,
                sectionMaterialGenerations,
                revisionSink()
        );
        activeViewFarFieldMicros += (System.nanoTime() - stageStartNanos) / 1_000L;
        stageStartNanos = System.nanoTime();

        List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries = new ArrayList<>();
        for (SectionKey key : admission.baseSections()) {
            RtAccelerationStructure blas = sections.get(key);
            if (blas != null) {
                baseEntries.add(Map.entry(key, blas));
            }
        }
        Comparator<Map.Entry<SectionKey, RtAccelerationStructure>> stableSlotOrder =
                Comparator.comparingInt(entry -> {
            Integer slot = materialState.slotFor(entry.getKey());
            if (slot == null) {
                throw new IllegalStateException("missing RT section material slot for " + entry.getKey());
            }
            return slot;
        });
        baseEntries.sort(stableSlotOrder);
        List<RtFarFieldBlasCache.ActiveCell> farFieldCells = new ArrayList<>(farFieldBlasCache.activeCells());
        farFieldCells.sort(Comparator.comparingInt(RtFarFieldBlasCache.ActiveCell::materialSlot));

        List<SectionKey> coveredSectionKeys = new ArrayList<>();
        List<ActiveInstanceIdentity> nextIdentities = new ArrayList<>(baseEntries.size() + farFieldCells.size());
        for (Map.Entry<SectionKey, RtAccelerationStructure> entry : baseEntries) {
            Integer materialSlot = materialState.slotFor(entry.getKey());
            if (materialSlot == null) {
                throw new IllegalStateException("missing RT section material slot for " + entry.getKey());
            }
            nextIdentities.add(cachedActiveInstanceIdentity(
                    entry.getKey(),
                    entry.getValue().deviceAddress(),
                    materialSlot
            ));
            coveredSectionKeys.add(entry.getKey());
        }
        int farFieldMaterialSlotOffset = materialState.slotCount();
        for (RtFarFieldBlasCache.ActiveCell farFieldCell : farFieldCells) {
            nextIdentities.add(cachedActiveInstanceIdentity(
                    farFieldCell.cell().key(),
                    farFieldCell.blas().deviceAddress(),
                    Math.addExact(farFieldMaterialSlotOffset, farFieldCell.materialSlot())
            ));
            coveredSectionKeys.addAll(farFieldCell.cell().sourceSections());
        }
        coveredSectionKeys = RendererViewState.canonicalSectionKeys(coveredSectionKeys);
        List<ActiveInstanceIdentity> immutableIdentities = List.copyOf(nextIdentities);
        if (!immutableIdentities.equals(activeInstanceIdentities)) {
            if (RtTakeoverTimeline.edgeLoggingEnabled()) {
                activeViewIdentityChanges++;
                activeViewIdentityAdded += differenceCount(immutableIdentities, activeInstanceIdentities);
                activeViewIdentityRemoved += differenceCount(activeInstanceIdentities, immutableIdentities);
            }
            activeInstanceIdentities = immutableIdentities;
            sceneRevision++;
        }
        activeViewCollectSortMicros += (System.nanoTime() - stageStartNanos) / 1_000L;
        stageStartNanos = System.nanoTime();
        int uncoveredSections = uncoveredAuthoritativeViewSections(
                viewState,
                residentSectionKeys,
                coveredSectionKeys
        );
        activeViewCoverageMicros += (System.nanoTime() - stageStartNanos) / 1_000L;
        ActiveViewTlasInstances tlasInstances = tlasInstancesForActiveView(
                baseEntries,
                farFieldCells,
                immutableIdentities,
                coveredSectionKeys
        );
        cachedActiveView = new ActiveViewSnapshot(
                baseEntries,
                farFieldCells,
                admission.farFieldCells(),
                coveredSectionKeys,
                tlasInstances.instances(),
                tlasInstances.instanceLayoutHash(),
                uncoveredSections
        );
        cachedActiveViewGeometryRevision = geometryRevision;
        cachedActiveViewMaterialRevision = materialRevision;
        cachedRendererViewRevision = viewState.revision();
        cachedAdmissionViewState = viewState;
        cachedAdmissionRequiresView = admissionRequiresView;
        maybeLogActiveViewWindow();
        return cachedActiveView;
    }

    private ActiveViewTlasInstances tlasInstancesForActiveView(
            List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries,
            List<RtFarFieldBlasCache.ActiveCell> farFieldCells,
            List<ActiveInstanceIdentity> activeIdentities,
            List<SectionKey> coveredSectionKeys
    ) {
        List<RtAccelerationStructure.TlasInstance> instances = new ArrayList<>(
                baseEntries.size() + farFieldCells.size()
        );
        int identityIndex = 0;
        for (Map.Entry<SectionKey, RtAccelerationStructure> entry : baseEntries) {
            ActiveInstanceIdentity identity = activeIdentities.get(identityIndex++);
            Integer materialSlot = materialState.slotFor(entry.getKey());
            if (materialSlot == null) {
                throw new IllegalStateException("missing RT section material slot for " + entry.getKey());
            }
            instances.add(cachedSectionTlasInstance(
                    identity,
                    entry.getKey(),
                    entry.getValue().deviceAddress(),
                    materialSlot
            ));
        }
        int farFieldMaterialSlotOffset = materialState.slotCount();
        for (RtFarFieldBlasCache.ActiveCell farFieldCell : farFieldCells) {
            ActiveInstanceIdentity identity = activeIdentities.get(identityIndex++);
            RtFarFieldProxyMeshBuilder.ProxyMesh proxyMesh = farFieldCell.proxyMesh();
            instances.add(cachedFarFieldTlasInstance(
                    identity,
                    farFieldCell.blas().deviceAddress(),
                    proxyMesh.originBlockX(),
                    proxyMesh.originBlockY(),
                    proxyMesh.originBlockZ(),
                    Math.addExact(farFieldMaterialSlotOffset, farFieldCell.materialSlot())
            ));
        }
        if (identityIndex != activeIdentities.size()) {
            throw new IllegalStateException("active TLAS identity count must match emitted instances");
        }
        if (activeTlasInstanceCache.size() > ACTIVE_TLAS_INSTANCE_CACHE_MAX_ENTRIES) {
            /*
             * The cache is an allocation throttle, not a lifetime owner. Clear
             * the advisory table rather than retaining a travelled-through
             * world's stale identities indefinitely; the next frame will
             * repopulate only the active immutable instances.
             */
            activeTlasInstanceCache.clear();
            activeIdentityCache.clear();
        }
        List<RtAccelerationStructure.TlasInstance> immutableInstances = List.copyOf(instances);
        return new ActiveViewTlasInstances(
                immutableInstances,
                sectionInstanceLayoutHash(immutableInstances, coveredSectionKeys)
        );
    }

    private ActiveInstanceIdentity cachedActiveInstanceIdentity(
            Object key,
            long blasDeviceAddress,
            int materialSlot
    ) {
        ActiveInstanceIdentity cached = activeIdentityCache.get(key);
        if (cached != null
                && cached.blasDeviceAddress() == blasDeviceAddress
                && cached.materialSlot() == materialSlot) {
            return cached;
        }
        ActiveInstanceIdentity created = new ActiveInstanceIdentity(key, blasDeviceAddress, materialSlot);
        activeIdentityCache.put(key, created);
        return created;
    }

    private RtAccelerationStructure.TlasInstance cachedSectionTlasInstance(
            ActiveInstanceIdentity identity,
            SectionKey sectionKey,
            long blasDeviceAddress,
            int materialSlot
    ) {
        RtAccelerationStructure.TlasInstance instance = activeTlasInstanceCache.get(identity);
        if (instance != null) {
            return instance;
        }
        RtAccelerationStructure.TlasInstance created = RtAccelerationStructure.TlasInstance.section(
                sectionKey,
                blasDeviceAddress,
                materialSlot
        );
        activeTlasInstanceCache.put(identity, created);
        return created;
    }

    private RtAccelerationStructure.TlasInstance cachedFarFieldTlasInstance(
            ActiveInstanceIdentity identity,
            long blasDeviceAddress,
            float originBlockX,
            float originBlockY,
            float originBlockZ,
            int materialSlot
    ) {
        RtAccelerationStructure.TlasInstance instance = activeTlasInstanceCache.get(identity);
        if (instance != null) {
            return instance;
        }
        RtAccelerationStructure.TlasInstance created = new RtAccelerationStructure.TlasInstance(
                blasDeviceAddress,
                originBlockX,
                originBlockY,
                originBlockZ,
                materialSlot
        );
        activeTlasInstanceCache.put(identity, created);
        return created;
    }

    public static RendererViewState physicalAdmissionView(
            RendererViewState logicalView,
            Set<SectionKey> retainedPresentationSectionKeys
    ) {
        Objects.requireNonNull(logicalView, "logicalView");
        Objects.requireNonNull(retainedPresentationSectionKeys, "retainedPresentationSectionKeys");
        if (!logicalView.authoritative() || retainedPresentationSectionKeys.isEmpty()
                || logicalView.containsAllVisibleSections(retainedPresentationSectionKeys)) {
            return logicalView;
        }
        LinkedHashSet<SectionKey> physicalSections = new LinkedHashSet<>(logicalView.visibleSectionKeys());
        physicalSections.addAll(retainedPresentationSectionKeys);
        return new RendererViewState(
                logicalView.revision(),
                true,
                logicalView.cameraValid(),
                logicalView.cameraSectionX(),
                logicalView.cameraSectionY(),
                logicalView.cameraSectionZ(),
                List.copyOf(physicalSections)
        );
    }

    public static ActiveViewRefresh activeViewRefresh(
            long cachedGeometryRevision,
            long geometryRevision,
            long cachedMaterialRevision,
            long materialRevision,
            boolean admissionInputsChanged
    ) {
        if (cachedGeometryRevision != geometryRevision || admissionInputsChanged) {
            return ActiveViewRefresh.TOPOLOGY;
        }
        return cachedMaterialRevision == materialRevision
                ? ActiveViewRefresh.HIT
                : ActiveViewRefresh.MATERIAL_ONLY;
    }

    public static boolean sameAdmissionInputs(RendererViewState first, RendererViewState second) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        return first.authoritative() == second.authoritative()
                && first.cameraValid() == second.cameraValid()
                && first.cameraSectionX() == second.cameraSectionX()
                && first.cameraSectionY() == second.cameraSectionY()
                && first.cameraSectionZ() == second.cameraSectionZ()
                && first.visibleSectionKeys().equals(second.visibleSectionKeys());
    }

    private void maybeLogActiveViewWindow() {
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        if (activeViewWindowStartNanos == 0L) {
            activeViewWindowStartNanos = now;
            rememberActiveViewTotals();
            return;
        }
        if (now - activeViewWindowStartNanos < 1_000_000_000L) {
            return;
        }
        RtTakeoverTimeline.logSmokeAggregate(
                "activeViewSnapshot",
                "windowMs=" + (now - activeViewWindowStartNanos) / 1_000_000L
                        + ", hits=" + (activeViewCacheHits - activeViewLastCacheHits)
                        + ", rebuilds=" + (activeViewRebuilds - activeViewLastRebuilds)
                        + ", invalidations={geometry="
                        + (activeViewGeometryInvalidations - activeViewLastGeometryInvalidations)
                        + ", material=" + (activeViewMaterialInvalidations - activeViewLastMaterialInvalidations)
                        + ", view=" + (activeViewRendererViewInvalidations - activeViewLastRendererViewInvalidations) + "}"
                        + ", micros={admission=" + (activeViewAdmissionMicros - activeViewLastAdmissionMicros)
                        + ", farField=" + (activeViewFarFieldMicros - activeViewLastFarFieldMicros)
                        + ", collectSort=" + (activeViewCollectSortMicros - activeViewLastCollectSortMicros)
                        + ", coverage=" + (activeViewCoverageMicros - activeViewLastCoverageMicros) + "}"
                        + ", admissionPlanCache={hits="
                        + (activeInstanceAdmission.cachedPlanHits() - activeViewLastAdmissionPlanCacheHits)
                        + ", misses="
                        + (activeInstanceAdmission.cachedPlanMisses() - activeViewLastAdmissionPlanCacheMisses)
                        + ", invocations="
                        + (activeInstanceAdmission.planInvocations() - activeViewLastAdmissionPlanInvocations)
                        + ", builds="
                        + (activeInstanceAdmission.planBuilds() - activeViewLastAdmissionPlanBuilds) + "}"
                        + ", admissionMembershipSnapshot={hits="
                        + (activeInstanceAdmission.cachedMembershipSnapshotHits()
                        - activeViewLastAdmissionMembershipSnapshotHits)
                        + ", misses="
                        + (activeInstanceAdmission.cachedMembershipSnapshotMisses()
                        - activeViewLastAdmissionMembershipSnapshotMisses) + "}"
                        + ", admissionConsumers={warmupPlanInvocations="
                        + (warmupPlanInvocations - activeViewLastWarmupPlanInvocations)
                        + ", warmupPlanBuilds="
                        + (warmupInstanceAdmission.planBuilds() - activeViewLastWarmupPlanBuilds)
                        + ", tlasBuildStats=" + (tlasBuildStatsCalls - activeViewLastTlasBuildStatsCalls)
                        + ", tlasBuildInput=" + (tlasBuildInputCalls - activeViewLastTlasBuildInputCalls) + "}"
                        + ", persistentTlasInput={hits="
                        + (tlasBuildInputCacheHits - activeViewLastTlasBuildInputCacheHits)
                        + ",misses=" + (tlasBuildInputCacheMisses - activeViewLastTlasBuildInputCacheMisses)
                        + ",missReasons={cold="
                        + (tlasBuildInputColdMisses - activeViewLastTlasBuildInputColdMisses)
                        + ",activeView="
                        + (tlasBuildInputActiveViewMisses - activeViewLastTlasBuildInputActiveViewMisses)
                        + ",scene=" + (tlasBuildInputSceneMisses - activeViewLastTlasBuildInputSceneMisses)
                        + ",geometry="
                        + (tlasBuildInputGeometryMisses - activeViewLastTlasBuildInputGeometryMisses)
                        + ",material="
                        + (tlasBuildInputMaterialMisses - activeViewLastTlasBuildInputMaterialMisses)
                        + ",texture="
                        + (tlasBuildInputTextureMisses - activeViewLastTlasBuildInputTextureMisses)
                        + ",pendingBuilds="
                        + (tlasBuildInputPendingBuildMisses - activeViewLastTlasBuildInputPendingBuildMisses)
                        + ",pendingTriangles="
                        + (tlasBuildInputPendingTriangleMisses - activeViewLastTlasBuildInputPendingTriangleMisses)
                        + ",cachedTriangles="
                        + (tlasBuildInputCachedTriangleMisses - activeViewLastTlasBuildInputCachedTriangleMisses)
                        + "}}"
                        + ", identityDelta={changes="
                        + (activeViewIdentityChanges - activeViewLastIdentityChanges)
                        + ", added=" + (activeViewIdentityAdded - activeViewLastIdentityAdded)
                        + ", removed=" + (activeViewIdentityRemoved - activeViewLastIdentityRemoved) + "}"
                        + ", admissionState={sourceSections=" + activeViewLastSourceSectionCount
                        + ", baseCapacity=" + activeViewLastBaseCapacity
                        + ", requiresView=" + activeViewLastAdmissionRequiresView
                        + ", cachedRequiresView=" + activeViewLastCachedAdmissionRequiresView
                        + ", geometryChanged=" + activeViewLastGeometryChanged
                        + ", materialChanged=" + activeViewLastMaterialChanged
                        + ", inputsChanged=" + activeViewLastAdmissionInputsChanged + "}"
        );
        activeViewWindowStartNanos = now;
        rememberActiveViewTotals();
    }

    private void rememberActiveViewTotals() {
        activeViewLastCacheHits = activeViewCacheHits;
        activeViewLastRebuilds = activeViewRebuilds;
        activeViewLastGeometryInvalidations = activeViewGeometryInvalidations;
        activeViewLastMaterialInvalidations = activeViewMaterialInvalidations;
        activeViewLastRendererViewInvalidations = activeViewRendererViewInvalidations;
        activeViewLastAdmissionMicros = activeViewAdmissionMicros;
        activeViewLastFarFieldMicros = activeViewFarFieldMicros;
        activeViewLastCollectSortMicros = activeViewCollectSortMicros;
        activeViewLastCoverageMicros = activeViewCoverageMicros;
        activeViewLastAdmissionPlanCacheHits = activeInstanceAdmission.cachedPlanHits();
        activeViewLastAdmissionPlanCacheMisses = activeInstanceAdmission.cachedPlanMisses();
        activeViewLastAdmissionMembershipSnapshotHits = activeInstanceAdmission.cachedMembershipSnapshotHits();
        activeViewLastAdmissionMembershipSnapshotMisses = activeInstanceAdmission.cachedMembershipSnapshotMisses();
        activeViewLastAdmissionPlanInvocations = activeInstanceAdmission.planInvocations();
        activeViewLastAdmissionPlanBuilds = activeInstanceAdmission.planBuilds();
        activeViewLastWarmupPlanInvocations = warmupPlanInvocations;
        activeViewLastWarmupPlanBuilds = warmupInstanceAdmission.planBuilds();
        activeViewLastTlasBuildStatsCalls = tlasBuildStatsCalls;
        activeViewLastTlasBuildInputCalls = tlasBuildInputCalls;
        activeViewLastTlasBuildInputCacheHits = tlasBuildInputCacheHits;
        activeViewLastTlasBuildInputCacheMisses = tlasBuildInputCacheMisses;
        activeViewLastTlasBuildInputColdMisses = tlasBuildInputColdMisses;
        activeViewLastTlasBuildInputActiveViewMisses = tlasBuildInputActiveViewMisses;
        activeViewLastTlasBuildInputSceneMisses = tlasBuildInputSceneMisses;
        activeViewLastTlasBuildInputGeometryMisses = tlasBuildInputGeometryMisses;
        activeViewLastTlasBuildInputMaterialMisses = tlasBuildInputMaterialMisses;
        activeViewLastTlasBuildInputTextureMisses = tlasBuildInputTextureMisses;
        activeViewLastTlasBuildInputPendingBuildMisses = tlasBuildInputPendingBuildMisses;
        activeViewLastTlasBuildInputPendingTriangleMisses = tlasBuildInputPendingTriangleMisses;
        activeViewLastTlasBuildInputCachedTriangleMisses = tlasBuildInputCachedTriangleMisses;
        activeViewLastIdentityChanges = activeViewIdentityChanges;
        activeViewLastIdentityAdded = activeViewIdentityAdded;
        activeViewLastIdentityRemoved = activeViewIdentityRemoved;
        activeViewLastSourceSectionCount = sectionSourceMeshes.size();
        activeViewLastBaseCapacity = activeInstanceAdmission.baseCapacityHighWater();
        activeViewLastAdmissionRequiresView = activeInstanceAdmission.viewAffectsAdmission(
                viewState,
                residentSectionKeys,
                sections.keySet()
        );
        activeViewLastCachedAdmissionRequiresView = cachedAdmissionRequiresView;
        activeViewLastGeometryChanged = cachedActiveViewGeometryRevision != geometryRevision;
        activeViewLastMaterialChanged = cachedActiveViewMaterialRevision != materialRevision;
        activeViewLastAdmissionInputsChanged = cachedRendererViewRevision < 0L
                || (activeViewLastAdmissionRequiresView || cachedAdmissionRequiresView)
                && !sameAdmissionInputs(cachedAdmissionViewState, viewState);
    }

    private static int differenceCount(List<ActiveInstanceIdentity> left, List<ActiveInstanceIdentity> right) {
        int count = 0;
        int leftIndex = 0;
        int rightIndex = 0;
        while (leftIndex < left.size()) {
            ActiveInstanceIdentity leftIdentity = left.get(leftIndex);
            while (rightIndex < right.size()
                    && right.get(rightIndex).materialSlot() < leftIdentity.materialSlot()) {
                rightIndex++;
            }
            if (rightIndex >= right.size()
                    || right.get(rightIndex).materialSlot() != leftIdentity.materialSlot()
                    || !right.get(rightIndex).equals(leftIdentity)) {
                count++;
            }
            leftIndex++;
        }
        return count;
    }

    /**
     * Separates section admission bookkeeping from the later Vulkan build
     * scheduler.  A large acceptFrameUpdate sectionEnqueue sample must not be
     * attributed to GPU work until this ledger proves which owner consumed the
     * CPU time.  Logging is bounded to one aggregate per smoke second.
     */
    private static final class EnqueueTiming {
        private long windowStartNanos;
        private long calls;
        private long totalNanos;
        private long lifecycleNanos;
        private long priorityNanos;
        private long sourceBookkeepingNanos;
        private long materialCompatibilityNanos;
        private long queueAdmissionNanos;
        private long meshes;
        private long removals;
        private long materialOnlyUpdates;
        private long queuedGeometryUpdates;
        private long fullResyncs;

        private void record(
                long totalNanos,
                long lifecycleNanos,
                long priorityNanos,
                long sourceBookkeepingNanos,
                long materialCompatibilityNanos,
                long queueAdmissionNanos,
                int meshes,
                int removals,
                int materialOnlyUpdates,
                int queuedGeometryUpdates,
                boolean fullResync
        ) {
            long now = System.nanoTime();
            if (windowStartNanos == 0L) {
                windowStartNanos = now;
            }
            calls++;
            this.totalNanos += totalNanos;
            this.lifecycleNanos += lifecycleNanos;
            this.priorityNanos += priorityNanos;
            this.sourceBookkeepingNanos += sourceBookkeepingNanos;
            this.materialCompatibilityNanos += materialCompatibilityNanos;
            this.queueAdmissionNanos += queueAdmissionNanos;
            this.meshes += meshes;
            this.removals += removals;
            this.materialOnlyUpdates += materialOnlyUpdates;
            this.queuedGeometryUpdates += queuedGeometryUpdates;
            if (fullResync) {
                fullResyncs++;
            }
            if (now - windowStartNanos < 1_000_000_000L) {
                return;
            }
            RtTakeoverTimeline.logSmokeAggregate(
                    "sectionBlasEnqueue",
                    "windowMs=" + (now - windowStartNanos) / 1_000_000L
                            + ", calls=" + calls
                            + ", meshes=" + this.meshes
                            + ", removals=" + this.removals
                            + ", materialOnly=" + this.materialOnlyUpdates
                            + ", queuedGeometry=" + this.queuedGeometryUpdates
                            + ", fullResyncs=" + fullResyncs
                            + ", micros={total=" + this.totalNanos / 1_000L
                            + ", lifecycle=" + this.lifecycleNanos / 1_000L
                            + ", priority=" + this.priorityNanos / 1_000L
                            + ", sourceBookkeeping=" + this.sourceBookkeepingNanos / 1_000L
                            + ", materialCompatibility=" + this.materialCompatibilityNanos / 1_000L
                            + ", queueAdmission=" + this.queueAdmissionNanos / 1_000L + "}"
            );
            clear(now);
        }

        private void clear(long now) {
            windowStartNanos = now;
            calls = 0L;
            totalNanos = 0L;
            lifecycleNanos = 0L;
            priorityNanos = 0L;
            sourceBookkeepingNanos = 0L;
            materialCompatibilityNanos = 0L;
            queueAdmissionNanos = 0L;
            meshes = 0L;
            removals = 0L;
            materialOnlyUpdates = 0L;
            queuedGeometryUpdates = 0L;
            fullResyncs = 0L;
        }
    }

    private static final class FrameBudgetTiming {
        private long passes;
        private long totalMicros;
        private long recordingPollMicros;
        private long recordingScanMicros;
        private long recordingCompleteMicros;
        private long recordingNativeSubmitMicros;
        private long gpuPollApplyMicros;
        private long gpuPollMicros;
        private long gpuApplyMicros;
        private long coverageLimitsMicros;
        private long capacityMicros;
        private long drainMicros;
        private long recordingEnqueueMicros;
        private long bookkeepingMicros;
        private long farFieldMicros;
        private long windowStartNanos;
        private long lastPasses;
        private long lastTotalMicros;
        private long lastRecordingPollMicros;
        private long lastRecordingScanMicros;
        private long lastRecordingCompleteMicros;
        private long lastRecordingNativeSubmitMicros;
        private long lastGpuPollApplyMicros;
        private long lastGpuPollMicros;
        private long lastGpuApplyMicros;
        private long lastCoverageLimitsMicros;
        private long lastCapacityMicros;
        private long lastDrainMicros;
        private long lastRecordingEnqueueMicros;
        private long lastBookkeepingMicros;
        private long lastFarFieldMicros;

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
                    "sectionBlasBudget",
                    "windowMs=" + (now - windowStartNanos) / 1_000_000L
                            + ", passes=" + delta(passes, lastPasses)
                            + ", totalMicros=" + delta(totalMicros, lastTotalMicros)
                            + ", stages={recordingPoll=" + delta(recordingPollMicros, lastRecordingPollMicros)
                            + ", gpuPollApply=" + delta(gpuPollApplyMicros, lastGpuPollApplyMicros)
                            + ", coverageLimits=" + delta(coverageLimitsMicros, lastCoverageLimitsMicros)
                            + ", capacity=" + delta(capacityMicros, lastCapacityMicros)
                            + ", drain=" + delta(drainMicros, lastDrainMicros)
                            + ", recordingEnqueue=" + delta(recordingEnqueueMicros, lastRecordingEnqueueMicros)
                            + ", bookkeeping=" + delta(bookkeepingMicros, lastBookkeepingMicros)
                            + ", farField=" + delta(farFieldMicros, lastFarFieldMicros) + "}"
                            + ", recordingDetail={scan=" + delta(recordingScanMicros, lastRecordingScanMicros)
                            + ", complete=" + delta(recordingCompleteMicros, lastRecordingCompleteMicros)
                            + ", nativeSubmit=" + delta(recordingNativeSubmitMicros, lastRecordingNativeSubmitMicros) + "}"
                            + ", gpuDetail={poll=" + delta(gpuPollMicros, lastGpuPollMicros)
                            + ", apply=" + delta(gpuApplyMicros, lastGpuApplyMicros) + "}"
            );
            windowStartNanos = now;
            remember();
        }

        private void remember() {
            lastPasses = passes;
            lastTotalMicros = totalMicros;
            lastRecordingPollMicros = recordingPollMicros;
            lastRecordingScanMicros = recordingScanMicros;
            lastRecordingCompleteMicros = recordingCompleteMicros;
            lastRecordingNativeSubmitMicros = recordingNativeSubmitMicros;
            lastGpuPollApplyMicros = gpuPollApplyMicros;
            lastGpuPollMicros = gpuPollMicros;
            lastGpuApplyMicros = gpuApplyMicros;
            lastCoverageLimitsMicros = coverageLimitsMicros;
            lastCapacityMicros = capacityMicros;
            lastDrainMicros = drainMicros;
            lastRecordingEnqueueMicros = recordingEnqueueMicros;
            lastBookkeepingMicros = bookkeepingMicros;
            lastFarFieldMicros = farFieldMicros;
        }

        private static long delta(long current, long previous) {
            return Math.max(0L, current - previous);
        }
    }

    public static int uncoveredAuthoritativeViewSections(
            RendererViewState viewState,
            Set<SectionKey> residentSectionKeys,
            List<SectionKey> coveredSectionKeys
    ) {
        if (!viewState.authoritative()) {
            return 0;
        }
        int uncovered = 0;
        for (SectionKey visibleSectionKey : viewState.visibleSectionKeys()) {
            if (!RendererViewState.containsCanonicalSection(coveredSectionKeys, visibleSectionKey)) {
                uncovered++;
            }
        }
        return uncovered;
    }

    private int sectionInstanceLayoutHash(
            List<RtAccelerationStructure.TlasInstance> instances,
            List<SectionKey> coveredSectionKeys
    ) {
        int result = 1;
        for (RtAccelerationStructure.TlasInstance instance : instances) {
            result = 31 * result + instance.customIndex();
            result = 31 * result + Float.floatToIntBits(instance.translateX());
            result = 31 * result + Float.floatToIntBits(instance.translateY());
            result = 31 * result + Float.floatToIntBits(instance.translateZ());
        }
        for (SectionKey key : coveredSectionKeys) {
            result = 31 * result + key.x();
            result = 31 * result + key.y();
            result = 31 * result + key.z();
        }
        return result;
    }

    public synchronized TlasBuildStats snapshotTlasBuildStats() {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }

        tlasBuildStatsCalls++;
        boolean preserveCommittedView = shouldPreserveActiveViewDuringForegroundConvergence(
                cachedActiveViewGeometryRevision >= 0L && cachedActiveViewMaterialRevision >= 0L,
                viewState.authoritative(),
                !authoritativeForegroundSectionKeys.isEmpty(),
                hasIncompleteForegroundCoverage()
        );
        ActiveViewSnapshot activeView = preserveCommittedView ? cachedActiveView : activeViewSnapshot();
        int activeInstances = Math.addExact(activeView.baseEntries().size(), activeView.farFieldCells().size());
        return new TlasBuildStats(
                sceneRevision,
                preserveCommittedView ? cachedActiveViewGeometryRevision : geometryRevision,
                preserveCommittedView ? cachedActiveViewMaterialRevision : materialRevision,
                activeInstances,
                Math.addExact(
                        Math.addExact(pendingSectionBuildCount(), farFieldBlasCache.pendingDesiredBuilds()),
                        activeView.uncoveredSections()
                ),
                pendingSectionBuildTriangles(),
                Math.addExact(cachedTriangles, farFieldBlasCache.activeTriangles())
        );
    }

    /**
     * Proves that interactive topology targets are represented by live BLAS ownership.
     * The device uses this before bypassing streaming TLAS coalescing, so urgency
     * can never be consumed by a rebuild that still references pre-edit geometry.
     */
    public synchronized boolean matchesActiveContentTargets(
            Map<SectionKey, Long> expectedPresentRevisions,
            Set<SectionKey> expectedAbsentSections
    ) {
        Objects.requireNonNull(expectedPresentRevisions, "expectedPresentRevisions");
        Objects.requireNonNull(expectedAbsentSections, "expectedAbsentSections");
        if (!Collections.disjoint(expectedPresentRevisions.keySet(), expectedAbsentSections)) {
            throw new IllegalArgumentException("interactive terrain targets must be disjoint");
        }
        for (Map.Entry<SectionKey, Long> target : expectedPresentRevisions.entrySet()) {
            if (target.getValue() < 0L) {
                throw new IllegalArgumentException("interactive content revisions must not be negative");
            }
            Long activeRevision = activeSectionContentRevisions.get(target.getKey());
            if (!sections.containsKey(target.getKey())
                    || activeRevision == null
                    || activeRevision < target.getValue()) {
                return false;
            }
        }
        for (SectionKey key : expectedAbsentSections) {
            if (sections.containsKey(Objects.requireNonNull(key, "expected absent section"))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Keeps stats and readiness on the committed active view while an immutable
     * foreground successor is incomplete. Refreshing admission here would sort
     * and freeze a full intermediate view even though the world-TLAS owner is
     * required to reject that generation later.
     */
    public static boolean shouldPreserveActiveViewDuringForegroundConvergence(
            boolean cachedActiveViewAvailable,
            boolean authoritativeViewEstablished,
            boolean authoritativeForegroundEstablished,
            boolean foregroundCoverageIncomplete
    ) {
        return cachedActiveViewAvailable
                && authoritativeViewEstablished
                && authoritativeForegroundEstablished
                && foregroundCoverageIncomplete;
    }

    /** Returns the material generation token without materializing an active-view snapshot. */
    public synchronized long materialRevision() {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }
        return materialRevision;
    }

    /**
     * Returns the stable section-slot namespace size without materializing an
     * active view. Dynamic TLAS scheduling must not trigger a camera-dependent
     * Base/FarField admission rebuild merely to obtain its custom-index offset.
     */
    synchronized int materialSlotCount() {
        return materialState.slotCount();
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        pendingBuilds.clear();
        RuntimeException failure = null;
        failure = closePendingAsyncBuildCollecting(failure);
        asyncBuildSubmissionExecutor.shutdown();
        try {
            farFieldBlasCache.close();
        } catch (RuntimeException ex) {
            failure = appendFailure(failure, ex);
        }
        failure = closeAllSectionsCollecting(failure);
        failure = closeAllRetiredSectionBlasesCollecting(failure);
        try {
            sections.clear();
            sectionTriangleCounts.clear();
            sectionBlasStorageBytes.clear();
            sectionMaterials.clear();
            sourceMeshMaterials.clear();
            sectionSourceMeshes.clear();
            deferredEmptySectionRemovals.clear();
            interactiveBuildPrioritySectionKeys.clear();
            residentSectionKeys.clear();
            cachedActiveSectionContentRevisions = Map.of();
            cachedContentRevisionView = ActiveViewSnapshot.empty();
            cachedContentRevisionSceneRevision = -1L;
            cachedContentRevisionGeometryRevision = -1L;
            cachedContentRevisionMaterialRevision = -1L;
            sectionGeometryGenerations.clear();
            sectionMaterialGenerations.clear();
            clearMaterialSlots();
            cachedTriangles = 0L;
            cachedBlasBytes = 0L;
            cachedSourceMeshBytes = 0L;
            retiredSectionBlasBytes = 0L;
        } finally {
            if (failure != null) {
                throw failure;
            }
        }
    }

    private void enqueueOrRemoveEmptyMesh(SectionTriangleMesh mesh) {
        Objects.requireNonNull(mesh, "mesh");
        if (mesh.triangleCount() == 0) {
            invalidatePendingAsyncBuild(mesh.key());
            emptyMeshes++;
            pendingBuilds.cancel(mesh.key());
            int effectiveSourceFlags = desiredSectionSourceFlags.getOrDefault(mesh.key(), 0);
            if (interactiveBuildPrioritySectionKeys.contains(mesh.key())) {
                /* Preserve interactive authority across a later streaming snapshot of the same target. */
                effectiveSourceFlags |= SceneUpdateBatch.SOURCE_BLOCK_MUTATION;
            }
            if (deferEmptySectionRemoval(
                    sections.containsKey(mesh.key()),
                    retainedPresentationSectionKeys.contains(mesh.key()),
                    effectiveSourceFlags
            )) {
                deferredEmptySectionRemovals.add(mesh.key());
                return;
            }
            deferredEmptySectionRemovals.remove(mesh.key());
            interactiveBuildPrioritySectionKeys.remove(mesh.key());
            removeSection(mesh.key());
            return;
        }
        deferredEmptySectionRemovals.remove(mesh.key());
        SectionTriangleMesh previous = sectionSourceMeshes.get(mesh.key());
        RtSceneMaterialTable.SectionMaterial previousMaterial = sourceMeshMaterials.get(mesh.key());
        RtSceneMaterialTable.SectionMaterial material = materialForMesh(mesh, previousMaterial);
        boolean materialChanged = !material.equals(previousMaterial);
        if (previous != null && baseGeometryMatches(previous, mesh)) {
            /*
             * Exact BLAS ownership follows Base geometry, not the Java mesh object
             * or its independently changing material payload. Minecraft lighting,
             * tint and animated texture updates may replace the immutable source
             * object while an equivalent vertex/index generation is in flight.
             * Keep that GPU build valid, but still advance proxy/material generations
             * through recordSourceMesh when their stricter signatures changed.
             */
            recordSourceMesh(mesh, false, materialChanged);
            sourceMeshMaterials.put(mesh.key(), material);
            pendingBuilds.ensureSectionCapacity(sectionSourceMeshes.size());
            cachedRendererViewRevision = -1L;
            if (!sections.containsKey(mesh.key())
                    && !pendingBuildOwnership.ownsSection(mesh.key(), pendingBuilds)) {
                pendingBuilds.enqueue(mesh);
            }
            return;
        }
        invalidatePendingAsyncBuild(mesh.key());
        recordSourceMesh(mesh, false, materialChanged);
        sourceMeshMaterials.put(mesh.key(), material);
        pendingBuilds.ensureSectionCapacity(sectionSourceMeshes.size());
        cachedRendererViewRevision = -1L;
        pendingBuilds.enqueue(mesh);
    }

    public static boolean sameExactBlasGeneration(
            SectionTriangleMesh previous,
            SectionTriangleMesh candidate
    ) {
        Objects.requireNonNull(candidate, "candidate");
        return previous != null
                && baseGeometryMatches(previous, candidate);
    }

    private boolean updateMaterialForCompatibleResidentGeometry(SectionTriangleMesh mesh) {
        SectionTriangleMesh previousMesh = sectionSourceMeshes.get(mesh.key());
        if (previousMesh == null || !sections.containsKey(mesh.key()) || !baseGeometryMatches(previousMesh, mesh)) {
            return false;
        }
        RtSceneMaterialTable.SectionMaterial material = materialForMesh(
                mesh,
                sourceMeshMaterials.getOrDefault(mesh.key(), sectionMaterials.get(mesh.key()))
        );
        invalidatePendingAsyncBuild(mesh.key());
        pendingBuilds.cancel(mesh.key());
        promoteCompatibleActiveContentRevision(mesh.key());
        if (material.equals(sectionMaterials.get(mesh.key()))) {
            interactiveBuildPrioritySectionKeys.remove(mesh.key());
            return true;
        }
        recordSourceMesh(mesh, false, true);
        sourceMeshMaterials.put(mesh.key(), material);
        sectionMaterials.put(mesh.key(), material);
        updateMaterialSlot(mesh.key(), material);
        materialRevision++;
        interactiveBuildPrioritySectionKeys.remove(mesh.key());
        return true;
    }

    private void promoteCompatibleActiveContentRevision(SectionKey key) {
        Long desiredRevision = desiredSectionContentRevisions.get(key);
        Long activeRevision = activeSectionContentRevisions.get(key);
        if (desiredRevision == null || activeRevision == null) {
            throw new IllegalStateException("compatible resident section is missing content ownership: " + key);
        }
        if (desiredRevision <= activeRevision) {
            return;
        }

        activeSectionContentRevisions.put(key, desiredRevision);
        cachedContentRevisionSceneRevision = -1L;
        cachedTlasBuildInput = null;
        if (interactiveBuildPrioritySectionKeys.contains(key)
                || interactiveTopologySource(desiredSectionSourceFlags.getOrDefault(key, 0))) {
            /*
             * A material-compatible block edit keeps the same BLAS address, but
             * its content revision still has to cross the atomic world-scene
             * publication boundary. Advance the publication generation so the
             * urgent TLAS transaction cannot be mistaken for an unchanged scene.
             */
            sceneRevision = Math.incrementExact(sceneRevision);
        }
    }

    private static RtSceneMaterialTable.SectionMaterial materialForMesh(
            SectionTriangleMesh mesh,
            RtSceneMaterialTable.SectionMaterial reusable
    ) {
        return reusable != null && reusable.matchesMesh(mesh)
                ? reusable
                : RtSceneMaterialTable.SectionMaterial.fromMesh(mesh);
    }

    private List<SectionTriangleMesh> submitAsyncBuildBatch(
            List<SectionTriangleMesh> meshes,
            boolean foregroundSubmission
    ) {
        List<SectionTriangleMesh> claimedMeshes = pendingBuildOwnership.claimAsync(meshes);
        if (claimedMeshes.isEmpty()) {
            return List.of();
        }
        PendingSectionBlasRecording recording = new PendingSectionBlasRecording(
                claimedMeshes,
                capturedContentRevisions(claimedMeshes),
                capturedSourceFlags(claimedMeshes),
                capturedSourceMaterials(claimedMeshes),
                foregroundSubmission,
                nextBuildSubmissionSequence.getAndIncrement()
        );
        for (SectionTriangleMesh mesh : claimedMeshes) {
            firstFrontFlightRecorder.record(
                    "blasAdmission",
                    mesh.key(),
                    recording.sequence(),
                    desiredSectionContentRevisions.getOrDefault(mesh.key(), -1L),
                    activeSectionContentRevisions.getOrDefault(mesh.key(), -1L),
                    desiredSectionSourceFlags.getOrDefault(mesh.key(), 0),
                    sections.containsKey(mesh.key()),
                    true,
                    false
            );
        }
        try {
            // Count admission on the render thread. The worker must not acquire
            // this cache's monitor before recording; processFrameBudget owns the
            // same monitor and would otherwise starve the recording queue while
            // bootstrap pumps repeatedly enter the scheduler.
            recordAsyncWorkerStart(recording);
            PrioritizedBuildTask task = new PrioritizedBuildTask(
                    foregroundSubmission,
                    recording.sequence(),
                    () -> {
                long submitStart = System.nanoTime();
                try {
                    RtAccelerationStructure.RecordedSectionBlasBuild recorded =
                            RtAccelerationStructure.recordSectionBlasBatch(
                                    device,
                                    allocator,
                                    commandContext,
                                    scratchAlignmentBytes,
                                    recording.meshes()
                            );
                    long elapsedNanos = System.nanoTime() - submitStart;
                    return new SubmittedSectionBlasBuild(recorded, elapsedNanos);
                } catch (RuntimeException | Error ex) {
                    throw ex;
                }
                    }
            );
            recording.start(task);
            asyncBuildSubmissionExecutor.execute(task);
            pendingAsyncRecordings.add(recording);
            recordingMembershipRevision = Math.incrementExact(recordingMembershipRevision);
            asyncBuildSubmissions++;
            return claimedMeshes;
        } catch (RuntimeException | Error ex) {
            pendingBuildOwnership.releaseAsync(claimedMeshes);
            throw ex;
        }
    }

    private Map<SectionKey, Long> capturedContentRevisions(List<SectionTriangleMesh> meshes) {
        Map<SectionKey, Long> revisions = new LinkedHashMap<>();
        for (SectionTriangleMesh mesh : meshes) {
            revisions.put(mesh.key(), desiredSectionContentRevisions.getOrDefault(mesh.key(), 0L));
        }
        return Map.copyOf(revisions);
    }

    private Map<SectionKey, Integer> capturedSourceFlags(List<SectionTriangleMesh> meshes) {
        Map<SectionKey, Integer> flags = new LinkedHashMap<>();
        for (SectionTriangleMesh mesh : meshes) {
            flags.put(mesh.key(), desiredSectionSourceFlags.getOrDefault(mesh.key(), 0));
        }
        return Map.copyOf(flags);
    }

    private Map<SectionKey, RtSceneMaterialTable.SectionMaterial> capturedSourceMaterials(
            List<SectionTriangleMesh> meshes
    ) {
        Map<SectionKey, RtSceneMaterialTable.SectionMaterial> materials = new LinkedHashMap<>();
        for (SectionTriangleMesh mesh : meshes) {
            materials.put(
                    mesh.key(),
                    Objects.requireNonNull(sourceMeshMaterials.get(mesh.key()), "section source material")
            );
        }
        return Map.copyOf(materials);
    }

    private static boolean pureNeighborSuccessor(int sourceFlags) {
        int unsafeSources = SceneUpdateBatch.SOURCE_BLOCK_MUTATION
                | SceneUpdateBatch.SOURCE_SECTION_REMOVAL
                | SceneUpdateBatch.SOURCE_FULL_RESYNC
                | SceneUpdateBatch.SOURCE_DIRECT_CONTENT;
        return (sourceFlags & SceneUpdateBatch.SOURCE_NEIGHBOR_DEPENDENCY) != 0
                && (sourceFlags & unsafeSources) == 0;
    }

    public static boolean shouldInstallInvalidatedResultAsCurrent(
            boolean staleResult,
            boolean currentSourceExists,
            boolean activeExists,
            int successorSourceFlags
    ) {
        return staleResult
                && currentSourceExists
                && !activeExists
                && pureNeighborSuccessor(successorSourceFlags);
    }

    private void pollPendingAsyncRecordings(
            long passStartNanos,
            long maxElapsedNanos,
            boolean firstWorldFrontPending
    ) {
        int completedRecordings = 0;
        while (!pendingAsyncRecordings.isEmpty()) {
            if (!withinFrameBudget(passStartNanos, maxElapsedNanos, completedRecordings)) {
                break;
            }
            boolean foregroundCoverageIncomplete = hasIncompleteForegroundCoverage();
            long detailStartNanos = System.nanoTime();
            int recordingIndex = nextSubmittableCompletedRecordingIndex(
                    viewState.authoritative(),
                    foregroundCoverageIncomplete,
                    firstWorldFrontPending
            );
            frameBudgetTiming.recordingScanMicros += elapsedMicros(detailStartNanos);
            if (recordingIndex < 0) {
                if (foregroundSubmissionGateActive(
                        viewState.authoritative(),
                        foregroundCoverageIncomplete,
                        firstWorldFrontPending
                )
                        && hasCompletedDeferredBackgroundRecording()) {
                    backgroundQueueHeadDeferrals++;
                }
                break;
            }
            PendingSectionBlasRecording recording = pendingAsyncRecordings.remove(recordingIndex);
            recordingMembershipRevision = Math.incrementExact(recordingMembershipRevision);
            SubmittedSectionBlasBuild submitted;
            detailStartNanos = System.nanoTime();
            try {
                submitted = recording.complete();
            } catch (RuntimeException | Error ex) {
                recordAsyncWorkerFailure(recording);
                pendingBuildOwnership.releaseAsync(recording.meshes());
                throw ex;
            }
            frameBudgetTiming.recordingCompleteMicros += elapsedMicros(detailStartNanos);
            recordAsyncWorkerCompletion(recording, submitted.submitElapsedNanos());
            detailStartNanos = System.nanoTime();
            RtAccelerationStructure.SectionBlasBuildSubmission submission = submitted.recorded().submit(commandContext);
            frameBudgetTiming.recordingNativeSubmitMicros += elapsedMicros(detailStartNanos);
            PendingSectionBlasBuild pending = new PendingSectionBlasBuild(
                    submission,
                    recording.meshes(),
                    recording.contentRevisions(),
                    recording.sourceFlags(),
                    recording.materials(),
                    recording.backgroundAdmission(),
                    recording.foregroundSubmission(),
                    recording.sequence()
            );
            recording.applyInvalidations(pending);
            pendingAsyncBuilds.add(pending);
            gpuInFlightMembershipRevision = Math.incrementExact(gpuInFlightMembershipRevision);
            pending.recordGpuSubmitted(buildPrioritySectionKeys);
            recordBuildBatchTelemetry(recording.meshes(), submitted.submitElapsedNanos());
            adaptiveBuildBudget.recordBuild(submitted.submitElapsedNanos(), hasAnyPendingSectionBuilds());
            completedRecordings++;
        }
    }

    private int nextSubmittableCompletedRecordingIndex(
            boolean authoritativeViewEstablished,
            boolean foregroundCoverageIncomplete,
            boolean firstWorldFrontPending
    ) {
        for (int index = 0; index < pendingAsyncRecordings.size(); index++) {
            PendingSectionBlasRecording recording = pendingAsyncRecordings.get(index);
            if (!recording.isDone()) {
                continue;
            }
            int activeForegroundSections = recording.activePreferredSectionCount(buildPrioritySectionKeys);
            boolean submit = shouldSubmitRecordedBuild(
                    authoritativeViewEstablished,
                    foregroundCoverageIncomplete,
                    firstWorldFrontPending,
                    activeForegroundSections
            );
            recording.recordSubmissionDecision(
                    viewState.revision(),
                    buildPrioritySectionKeys,
                    authoritativeViewEstablished,
                    foregroundCoverageIncomplete,
                    firstWorldFrontPending,
                    activeForegroundSections,
                    submit
            );
            if (submit) {
                return index;
            }
        }
        return -1;
    }

    private boolean hasCompletedDeferredBackgroundRecording() {
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            if (recording.isDone()
                    && recording.activePreferredSectionCount(buildPrioritySectionKeys) == 0) {
                return true;
            }
        }
        return false;
    }

    public static boolean shouldSubmitRecordedBuild(
            boolean authoritativeViewEstablished,
            boolean foregroundCoverageIncomplete,
            boolean firstWorldFrontPending,
            int activeForegroundSections
    ) {
        if (activeForegroundSections < 0) {
            throw new IllegalArgumentException("activeForegroundSections must not be negative");
        }
        return !foregroundSubmissionGateActive(
                authoritativeViewEstablished,
                foregroundCoverageIncomplete,
                firstWorldFrontPending
        )
                || activeForegroundSections > 0;
    }

    private static boolean foregroundSubmissionGateActive(
            boolean authoritativeViewEstablished,
            boolean foregroundCoverageIncomplete,
            boolean firstWorldFrontPending
    ) {
        return !authoritativeViewEstablished || foregroundCoverageIncomplete || firstWorldFrontPending;
    }

    private void recordAsyncWorkerStart(PendingSectionBlasRecording recording) {
        asyncBuildWorkerStarts++;
        lastAsyncWorkerSequence = recording.sequence();
        lastAsyncWorkerSections = recording.activeSectionCount();
        lastAsyncWorkerTriangles = recording.activeTriangleCount();
        recording.recordCreated(viewState.revision(), buildPrioritySectionKeys);
    }

    private void recordAsyncWorkerCompletion(PendingSectionBlasRecording recording, long elapsedNanos) {
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(elapsedNanos);
        asyncBuildWorkerCompletions++;
        lastAsyncWorkerSequence = recording.sequence();
        lastAsyncWorkerSections = recording.activeSectionCount();
        lastAsyncWorkerTriangles = recording.activeTriangleCount();
        lastAsyncWorkerSubmitMillis = elapsedMillis;
        maxAsyncWorkerSubmitMillis = Math.max(maxAsyncWorkerSubmitMillis, elapsedMillis);
        totalAsyncWorkerSubmitMillis += elapsedMillis;
        recording.recordCpuCompleted(elapsedNanos, buildPrioritySectionKeys);
    }

    private void recordAsyncWorkerFailure(PendingSectionBlasRecording recording) {
        asyncBuildWorkerFailures++;
        lastAsyncWorkerSequence = recording.sequence();
        lastAsyncWorkerSections = recording.activeSectionCount();
        lastAsyncWorkerTriangles = recording.activeTriangleCount();
    }

    private void pollPendingAsyncBuilds(
            long passStartNanos,
            long maxElapsedNanos,
            boolean firstWorldFrontPending
    ) {
        Iterator<PendingSectionBlasBuild> iterator = pendingAsyncBuilds.iterator();
        int appliedResults = 0;
        while (iterator.hasNext()) {
            PendingSectionBlasBuild pending = iterator.next();
            if (!pending.hasCompletedResults()) {
                long detailStartNanos = System.nanoTime();
                RtAccelerationStructure.CompletedSectionBlasBuild completed = pending.submission().completeIfReady();
                frameBudgetTiming.gpuPollMicros += elapsedMicros(detailStartNanos);
                if (completed == null) {
                    asyncBuildPollsNotReady++;
                    continue;
                }
                pending.complete(completed);
                pending.recordGpuCompleted(buildPrioritySectionKeys, completed.elapsedNanos());
                recordAsyncBuildLatencyTelemetry(completed.elapsedNanos());
                asyncBuildCompletions++;
            }

            while (pending.hasCompletedResults() && shouldApplyCompletedBuildResults(
                    firstWorldFrontPending,
                    withinFrameBudget(passStartNanos, maxElapsedNanos, appliedResults)
            )) {
                long detailStartNanos = System.nanoTime();
                try {
                    applyNextCompletedAsyncBuildResult(pending);
                } catch (RuntimeException ex) {
                    iterator.remove();
                    if (pending.activeSectionCount() > 0) {
                        gpuInFlightMembershipRevision = Math.incrementExact(gpuInFlightMembershipRevision);
                    }
                    pendingBuildOwnership.releaseAsync(pending.meshes());
                    try {
                        pending.close();
                    } catch (RuntimeException closeFailure) {
                        ex.addSuppressed(closeFailure);
                    }
                    throw ex;
                }
                frameBudgetTiming.gpuApplyMicros += elapsedMicros(detailStartNanos);
                appliedResults++;
            }
            if (pending.hasCompletedResults()) {
                break;
            }
            pending.recordApplied(buildPrioritySectionKeys);
            iterator.remove();
        }
    }

    public static boolean shouldApplyCompletedBuildResults(
            boolean firstWorldFrontPending,
            boolean withinFrameBudget
    ) {
        /*
         * The first front needs forward progress, but it must not turn a
         * completed GPU batch into an unbounded main-thread copy/apply pass.
         * withinFrameBudget already admits the first result in a pass, so this
         * preserves liveness without bypassing the caller's frame deadline.
         */
        return withinFrameBudget;
    }

    private List<SectionTriangleMesh> drainBuildBatch(
            AdaptiveBuildBudget.Limits limits,
            int submittedInPass,
            long trianglesSubmittedInPass,
            Set<SectionKey> foregroundSectionKeys
    ) {
        boolean foregroundSubmission = hasPendingPriorityBuilds(foregroundSectionKeys);
        AdaptiveBuildBudget.Limits submissionLimits = submissionLimits(limits, foregroundSubmission);
        int remainingBuilds = Math.min(
                submissionLimits.maxBuilds(),
                limits.maxBuilds() - submittedInPass
        );
        remainingBuilds = Math.min(
                remainingBuilds,
                maxAsyncBuildSectionsInFlight - pendingAsyncRetainedSectionCount()
        );
        if (!foregroundSubmission) {
            remainingBuilds = Math.min(
                    remainingBuilds,
                    remainingBackgroundCapacity(
                            maxAsyncBuildSectionsInFlight,
                            pendingBackgroundRetainedSectionCount()
                    )
            );
        }
        long remainingTriangles = Math.min(
                submissionLimits.maxTriangles(),
                limits.maxTriangles() - trianglesSubmittedInPass
        );
        long remainingBytes = maxAsyncBuildBytesInFlight - pendingAsyncRetainedBuildBytes();
        if (!foregroundSubmission) {
            remainingBytes = Math.min(
                    remainingBytes,
                    remainingBackgroundCapacity(
                            maxAsyncBuildBytesInFlight,
                            pendingBackgroundRetainedBuildBytes()
                    )
            );
        }
        if (remainingBuilds <= 0 || remainingTriangles <= 0L || remainingBytes <= 0L) {
            return List.of();
        }

        List<SectionTriangleMesh> buildBatch = new ArrayList<>(remainingBuilds);
        long trianglesInBatch = 0L;
        long bytesInBatch = 0L;
        while (buildBatch.size() < remainingBuilds) {
            if (foregroundSubmission && !hasPendingPriorityBuilds(foregroundSectionKeys)) {
                break;
            }
            SectionTriangleMesh mesh = pendingBuilds.pollNext(
                    buildBatch.size(),
                    trianglesInBatch,
                    remainingBuilds,
                    remainingTriangles,
                    bytesInBatch,
                    remainingBytes,
                    interactiveBuildPrioritySectionKeys,
                    foregroundSectionKeys
            );
            if (mesh == null) {
                break;
            }
            buildBatch.add(mesh);
            if (foregroundSectionKeys.contains(mesh.key())) {
                foregroundPriorityBuilds++;
            }
            trianglesInBatch += mesh.triangleCount();
            bytesInBatch += mesh.estimatedBytes();
        }
        return buildBatch;
    }

    public static AdaptiveBuildBudget.Limits submissionLimits(
            AdaptiveBuildBudget.Limits frameLimits,
            boolean foregroundSubmission
    ) {
        Objects.requireNonNull(frameLimits, "frameLimits");
        if (!foregroundSubmission) {
            return new AdaptiveBuildBudget.Limits(
                    Math.min(frameLimits.maxBuilds(), BACKGROUND_SUBMISSION_MAX_SECTIONS),
                    Math.min(frameLimits.maxTriangles(), BACKGROUND_SUBMISSION_MAX_TRIANGLES)
            );
        }
        return frameLimits;
    }

    public static AdaptiveBuildBudget.Limits foregroundBootstrapLimits(
            AdaptiveBuildBudget.Limits adaptiveLimits,
            int configuredMaxBuilds,
            long configuredMaxTriangles,
            boolean foregroundCoverageIncomplete
    ) {
        Objects.requireNonNull(adaptiveLimits, "adaptiveLimits");
        if (configuredMaxBuilds <= 0) {
            throw new IllegalArgumentException("configuredMaxBuilds must be positive");
        }
        if (configuredMaxTriangles <= 0L) {
            throw new IllegalArgumentException("configuredMaxTriangles must be positive");
        }
        /*
         * Bootstrap is priority, not a licence to discard the adaptive budget.
         * A large configured cap here submits one massive recording burst while
         * the first front is incomplete, exactly when frame pacing is most
         * vulnerable. The configured values remain validated as the cache
         * contract, while admission always follows measured throughput.
         */
        return adaptiveLimits;
    }

    private void buildAndReplaceSections(List<SectionTriangleMesh> meshes) {
        List<RtAccelerationStructure.SectionBlasBuildResult> results = RtAccelerationStructure.buildSectionBlasBatch(
                device,
                allocator,
                commandContext,
                scratchAlignmentBytes,
                meshes
        );
        int appliedResults = 0;
        try {
            for (RtAccelerationStructure.SectionBlasBuildResult result : results) {
                replaceSectionBlas(result.mesh(), result.blas());
                appliedResults++;
            }
        } catch (RuntimeException ex) {
            closeUnappliedResultsSuppressing(ex, results, appliedResults);
            throw ex;
        }
    }

    private void applyNextCompletedAsyncBuildResult(PendingSectionBlasBuild pending) {
        RtAccelerationStructure.SectionBlasBuildResult result = pending.nextCompletedResult();
        SectionTriangleMesh currentSourceMesh = sectionSourceMeshes.get(result.mesh().key());
        boolean invalidated = pending.resultWasInvalidated(result.mesh().key());
        boolean baseMatches = currentSourceMesh != null && baseGeometryMatches(currentSourceMesh, result.mesh());
        boolean staleResult = invalidated || currentSourceMesh == null || !baseMatches;
        boolean installAsCurrentGeneration = shouldInstallInvalidatedResultAsCurrent(
                staleResult,
                currentSourceMesh != null,
                sections.containsKey(result.mesh().key()),
                desiredSectionSourceFlags.getOrDefault(result.mesh().key(), 0)
        );
        boolean discard = staleResult && !installAsCurrentGeneration;
        firstFrontFlightRecorder.record(
                discard ? "gpuResultDiscard" : "gpuResultApply",
                result.mesh().key(),
                pending.sequence(),
                desiredSectionContentRevisions.getOrDefault(result.mesh().key(), -1L),
                activeSectionContentRevisions.getOrDefault(result.mesh().key(), -1L),
                desiredSectionSourceFlags.getOrDefault(result.mesh().key(), 0),
                sections.containsKey(result.mesh().key()),
                baseMatches,
                invalidated
        );
        if (discard) {
            result.blas().close();
            asyncBuildResultDiscards++;
        } else {
            replaceSectionBlas(
                    result.mesh(),
                    result.blas(),
                    pending.contentRevision(result.mesh().key()),
                    pending.material(result.mesh().key())
            );
        }
        pending.markCompletedResultApplied(result.mesh().key());
        if (!invalidated) {
            gpuInFlightMembershipRevision = Math.incrementExact(gpuInFlightMembershipRevision);
        }
        pendingBuildOwnership.releaseAsync(result.mesh());
    }

    private void replaceSectionBlas(SectionTriangleMesh mesh, RtAccelerationStructure blas) {
        replaceSectionBlas(
                mesh,
                blas,
                desiredSectionContentRevisions.getOrDefault(mesh.key(), 0L),
                Objects.requireNonNull(sourceMeshMaterials.get(mesh.key()), "section source material")
        );
    }

    private void replaceSectionBlas(
            SectionTriangleMesh mesh,
            RtAccelerationStructure blas,
            long contentRevision,
            RtSceneMaterialTable.SectionMaterial activeMaterial
    ) {
        SectionKey key = mesh.key();
        RtAccelerationStructure previous = sections.get(key);
        Integer previousTriangles = sectionTriangleCounts.get(key);
        Long previousStorageBytes = sectionBlasStorageBytes.get(key);
        if (previous != null) {
            RtSceneCausalityRecorder.recordSection(
                    RtSceneCausalityRecorder.BLAS_REMOVED,
                    key,
                    activeSectionContentRevisions.getOrDefault(key, -1L),
                    geometryRevision + 1L,
                    previous.storageBytes(),
                    1
            );
            retireSectionBlas(key, geometryRevision + 1L, previous);
        }

        sections.put(key, blas);
        addResidentSectionKey(key);
        if (previous == null) {
            completedBlasMembershipRevision = Math.incrementExact(completedBlasMembershipRevision);
        }
        activeSectionContentRevisions.put(key, contentRevision);
        firstFrontFlightRecorder.record(
                "activeInstalled",
                key,
                -1L,
                desiredSectionContentRevisions.getOrDefault(key, -1L),
                activeSectionContentRevisions.getOrDefault(key, -1L),
                desiredSectionSourceFlags.getOrDefault(key, 0),
                previous != null,
                true,
                false
        );
        RtFirstFrontCausalityRecorder.recordSection(
                "blasActiveInstalled",
                key,
                contentRevision,
                "triangles=" + mesh.triangleCount() + ", previousActive=" + (previous != null)
        );
        RtSceneCausalityRecorder.recordSection(
                RtSceneCausalityRecorder.BLAS_ACTIVE,
                key,
                contentRevision,
                geometryRevision + 1L,
                mesh.triangleCount(),
                previous == null ? 0 : 1
        );
        sectionTriangleCounts.put(key, mesh.triangleCount());
        sectionBlasStorageBytes.put(key, blas.storageBytes());
        RtSceneMaterialTable.SectionMaterial material = activeMaterial;
        if (material == null) {
            throw new IllegalStateException("missing RT section source material for " + key);
        }
        if (!sectionSourceMeshes.containsKey(key)) {
            recordSourceMesh(mesh, true, !material.equals(sectionMaterials.get(key)));
            sourceMeshMaterials.put(key, material);
        }
        sectionMaterials.put(key, material);
        updateMaterialSlot(key, material);
        builtSections++;
        cachedTriangles += mesh.triangleCount();
        if (previousTriangles != null) {
            cachedTriangles -= previousTriangles;
        }
        if (previousStorageBytes != null) {
            cachedBlasBytes -= previousStorageBytes;
        }
        cachedBlasBytes += blas.storageBytes();
        peakCachedBlasBytes = Math.max(peakCachedBlasBytes, cachedBlasBytes);
        totalTrianglesBuilt += mesh.triangleCount();
        geometryRevision++;
        materialRevision++;
        if (contentRevision == desiredSectionContentRevisions.getOrDefault(key, -1L)) {
            interactiveBuildPrioritySectionKeys.remove(key);
        }
        releaseCompletedSourceMesh(mesh);
        trimSourceMeshesUntilWithinBudget(null);
        evictCachedSectionsUntilWithinBudget(key);
    }

    private void recordBuildBatchTelemetry(List<SectionTriangleMesh> meshes, long elapsedNanos) {
        long triangles = 0L;
        for (SectionTriangleMesh mesh : meshes) {
            triangles += mesh.triangleCount();
        }
        recordBuildBatchTelemetry(meshes.size(), triangles, elapsedNanos);
    }

    private void recordBuildBatchTelemetry(int sectionCount, long triangleCount, long elapsedNanos) {
        lastBuildBatchSections = sectionCount;
        lastBuildBatchTriangles = triangleCount;
        long elapsedMillis = elapsedNanos / 1_000_000L;
        lastBuildBatchMillis = elapsedMillis;
        totalBuildBatchMillis += elapsedMillis;
        maxBuildBatchMillis = Math.max(maxBuildBatchMillis, elapsedMillis);
    }

    private void recordAsyncBuildLatencyTelemetry(long elapsedNanos) {
        long elapsedMillis = elapsedNanos / 1_000_000L;
        lastAsyncBuildLatencyMillis = elapsedMillis;
        totalAsyncBuildLatencyMillis += elapsedMillis;
        maxAsyncBuildLatencyMillis = Math.max(maxAsyncBuildLatencyMillis, elapsedMillis);
    }

    private void updateMaterialSlot(SectionKey key, RtSceneMaterialTable.SectionMaterial material) {
        materialState.submit(key, material);
    }

    private void recordSourceMesh(
            SectionTriangleMesh mesh,
            boolean forceProxyGeometryGeneration,
            boolean materialChanged
    ) {
        SectionTriangleMesh previous = sectionSourceMeshes.put(mesh.key(), mesh);
        if (previous == null) {
            sourceMeshMembershipRevision = Math.incrementExact(sourceMeshMembershipRevision);
            addResidentSectionKey(mesh.key());
        }
        if (previous != null) {
            cachedSourceMeshBytes -= previous.estimatedBytes();
        }
        cachedSourceMeshBytes = Math.addExact(cachedSourceMeshBytes, mesh.estimatedBytes());
        if (forceProxyGeometryGeneration
                || previous == null
                || !proxyGeometryMatches(previous, mesh)) {
            sectionGeometryGenerations.put(mesh.key(), nextSourceGeneration());
        } else if (!sectionGeometryGenerations.containsKey(mesh.key())) {
            throw new IllegalStateException("resident section is missing its proxy geometry generation");
        }
        if (materialChanged || previous == null) {
            sectionMaterialGenerations.put(mesh.key(), nextSourceGeneration());
        } else if (!sectionMaterialGenerations.containsKey(mesh.key())) {
            throw new IllegalStateException("resident section is missing its proxy material generation");
        }
    }

    private static boolean proxyGeometryMatches(SectionTriangleMesh first, SectionTriangleMesh second) {
        return first.hasSameProxyGeometry(second);
    }

    private static boolean baseGeometryMatches(SectionTriangleMesh first, SectionTriangleMesh second) {
        return first.hasSameBaseGeometry(second);
    }

    private void removeSourceMesh(SectionKey key) {
        SectionTriangleMesh removed = sectionSourceMeshes.remove(key);
        sourceMeshMaterials.remove(key);
        if (removed != null) {
            sourceMeshMembershipRevision = Math.incrementExact(sourceMeshMembershipRevision);
            cachedSourceMeshBytes = Math.max(0L, cachedSourceMeshBytes - removed.estimatedBytes());
            if (!sections.containsKey(key)) {
                removeResidentSectionKey(key);
            }
        }
    }

    /**
     * A completed exact BLAS owns all position/index data on the native side;
     * keeping the same Java mesh merely to prove TLAS liveness was the direct
     * cause of the 32-chunk heap runaway. Do not release a newer source that
     * arrived while this result was recording or executing.
     */
    private void releaseCompletedSourceMesh(SectionTriangleMesh completedMesh) {
        SectionKey key = completedMesh.key();
        if (sectionSourceMeshes.get(key) == completedMesh) {
            removeSourceMesh(key);
        }
    }

    /**
     * Bounds only CPU staging ownership. Pending recording/GPU submissions
     * retain their own mesh reference and are never invalidated here. A source
     * dropped before native ownership is established is re-requested from the
     * renderer-owned voxel snapshot by RendererCore, so an LRU decision cannot
     * silently become missing terrain.
     */
    private void trimSourceMeshesUntilWithinBudget(SectionKey protectedKey) {
        while (cachedSourceMeshBytes > maxCachedSourceMeshBytes) {
            SectionKey candidate = null;
            for (SectionKey key : sectionSourceMeshes.keySet()) {
                if (key.equals(protectedKey) || pendingBuildOwnership.ownsSection(key, pendingBuilds)) {
                    continue;
                }
                candidate = key;
                break;
            }
            if (candidate == null) {
                return;
            }
            removeSourceMesh(candidate);
        }
    }

    private void addResidentSectionKey(SectionKey key) {
        if (residentSectionKeys.add(Objects.requireNonNull(key, "section key"))) {
            residentSectionMembershipRevision = Math.incrementExact(residentSectionMembershipRevision);
        }
    }

    private void removeResidentSectionKey(SectionKey key) {
        if (residentSectionKeys.remove(Objects.requireNonNull(key, "section key"))) {
            residentSectionMembershipRevision = Math.incrementExact(residentSectionMembershipRevision);
        }
    }

    private long nextSourceGeneration() {
        sourceGeneration = Math.incrementExact(sourceGeneration);
        return sourceGeneration;
    }

    private long advanceResourceRevision() {
        geometryRevision = Math.incrementExact(geometryRevision);
        return geometryRevision;
    }

    private RtFarFieldBlasCache.RevisionSink revisionSink() {
        return farFieldRevisionSink;
    }

    static int grownMaterialSlotFaceCapacity(int currentCapacity, int requiredFaces) {
        return RtMaterialState.grownFaceCapacity(currentCapacity, requiredFaces);
    }

    private void tombstoneMaterialSlot(SectionKey key) {
        materialState.remove(key);
    }

    private void clearMaterialSlots() {
        materialState.clear();
        materialComposer.clear();
    }

    private static void logMaterialSnapshot(String stage, RtSceneMaterialTable.Snapshot snapshot) {
        RtSceneMaterialTable.SnapshotSignature signature = snapshot.signature();
        RtMaterialDiagnostics.materialSnapshotChanged(
                stage,
                snapshot.revision(),
                signature.sectionCount(),
                signature.faceCount(),
                signature.fallbackColorFaceCount(),
                signature.fluidFaceCount(),
                signature.emissiveFaceCount(),
                signature.textureRecords(),
                signature.texturePixels(),
                signature.textureRevision(),
                snapshot.instanceLayoutHash(),
                signature.sectionRecordHash(),
                signature.faceRecordHash()
        );
    }

    private static void closeUnappliedResultsSuppressing(
            RuntimeException failure,
            List<RtAccelerationStructure.SectionBlasBuildResult> results,
            int firstUnappliedIndex
    ) {
        for (int index = results.size() - 1; index >= firstUnappliedIndex; index--) {
            try {
                results.get(index).blas().close();
            } catch (RuntimeException ex) {
                failure.addSuppressed(ex);
            }
        }
    }

    private void removeSections(Set<SectionKey> removedSectionKeys) {
        for (SectionKey key : removedSectionKeys) {
            invalidatePendingAsyncBuild(key);
            pendingBuilds.cancel(key);
            deferredEmptySectionRemovals.remove(key);
            removeSection(key);
        }
    }

    public static boolean deferEmptySectionRemoval(boolean activeBlasPresent, boolean retainedByPresentation) {
        return deferEmptySectionRemoval(activeBlasPresent, retainedByPresentation, 0);
    }

    public static boolean deferEmptySectionRemoval(
            boolean activeBlasPresent,
            boolean retainedByPresentation,
            int sourceFlags
    ) {
        return activeBlasPresent
                && retainedByPresentation
                && !interactiveTopologySource(sourceFlags);
    }

    private static boolean interactiveTopologySource(int sourceFlags) {
        return (sourceFlags & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0;
    }

    private void releaseUnretainedEmptySections() {
        Iterator<SectionKey> iterator = deferredEmptySectionRemovals.iterator();
        while (iterator.hasNext()) {
            SectionKey key = iterator.next();
            if (retainedPresentationSectionKeys.contains(key)) {
                continue;
            }
            iterator.remove();
            removeSection(key);
        }
    }

    private void removeSection(SectionKey key) {
        RtAccelerationStructure removed = sections.get(key);
        if (removed != null) {
            RtSceneCausalityRecorder.recordSection(
                    RtSceneCausalityRecorder.BLAS_REMOVED,
                    key,
                    activeSectionContentRevisions.getOrDefault(key, -1L),
                    geometryRevision + 1L,
                    removed.storageBytes(),
                    0
            );
            retireSectionBlas(key, geometryRevision + 1L, removed);
            sections.remove(key);
            completedBlasMembershipRevision = Math.incrementExact(completedBlasMembershipRevision);
            Integer triangles = sectionTriangleCounts.remove(key);
            if (triangles != null) {
                cachedTriangles -= triangles;
            }
            Long storageBytes = sectionBlasStorageBytes.remove(key);
            if (storageBytes != null) {
                cachedBlasBytes -= storageBytes;
            }
            sectionMaterials.remove(key);
            tombstoneMaterialSlot(key);
            removedSections++;
            geometryRevision++;
            materialRevision++;
        }
        boolean sourceRemoved = sectionSourceMeshes.containsKey(key);
        removeSourceMesh(key);
        if (!sections.containsKey(key) && !sectionSourceMeshes.containsKey(key)) {
            removeResidentSectionKey(key);
        }
        sectionGeometryGenerations.remove(key);
        desiredSectionContentRevisions.remove(key);
        activeSectionContentRevisions.remove(key);
        desiredSectionSourceFlags.remove(key);
        interactiveBuildPrioritySectionKeys.remove(key);
        sectionMaterialGenerations.remove(key);
        if (sourceRemoved) {
            cachedRendererViewRevision = -1L;
        }
    }

    private void evictCachedSectionsUntilWithinBudget(SectionKey protectedKey) {
        while (cachedBlasResourcesOverBudget() && sections.size() > 1) {
            SectionKey evictedKey = firstEvictableSection(
                    sections.keySet(),
                    protectedKey,
                    retainedPresentationSectionKeys
            );
            if (evictedKey == null) {
                return;
            }
            RtAccelerationStructure evicted = Objects.requireNonNull(
                    sections.remove(evictedKey),
                    "selected section BLAS"
            );
            RtSceneCausalityRecorder.recordSection(
                    RtSceneCausalityRecorder.BLAS_REMOVED,
                    evictedKey,
                    activeSectionContentRevisions.getOrDefault(evictedKey, -1L),
                    geometryRevision + 1L,
                    evicted.storageBytes(),
                    2
            );
            retireSectionBlas(evictedKey, geometryRevision + 1L, evicted);
            completedBlasMembershipRevision = Math.incrementExact(completedBlasMembershipRevision);
            Integer triangles = sectionTriangleCounts.remove(evictedKey);
            if (triangles != null) {
                cachedTriangles -= triangles;
            }
            Long storageBytes = sectionBlasStorageBytes.remove(evictedKey);
            if (storageBytes != null) {
                cachedBlasBytes -= storageBytes;
            }
            sectionMaterials.remove(evictedKey);
            tombstoneMaterialSlot(evictedKey);
            removeSourceMesh(evictedKey);
            removeResidentSectionKey(evictedKey);
            evictedCachedSections++;
            removedSections++;
            geometryRevision++;
            materialRevision++;
        }
    }

    public static SectionKey firstEvictableSection(
            Iterable<SectionKey> sectionKeys,
            SectionKey protectedKey,
            Set<SectionKey> retainedPresentationSectionKeys
    ) {
        Objects.requireNonNull(sectionKeys, "sectionKeys");
        Objects.requireNonNull(retainedPresentationSectionKeys, "retainedPresentationSectionKeys");
        for (SectionKey key : sectionKeys) {
            Objects.requireNonNull(key, "section key");
            if (!key.equals(protectedKey) && !retainedPresentationSectionKeys.contains(key)) {
                return key;
            }
        }
        return null;
    }

    private boolean cachedResourcesOverBudget() {
        return cachedBlasResourcesOverBudget() || cachedSourceMeshBytes > maxCachedSourceMeshBytes;
    }

    private boolean cachedBlasResourcesOverBudget() {
        return sections.size() > effectiveMaxCachedSections || cachedBlasBytes > maxCachedBytes;
    }

    public static int grownPersistentSectionCapacity(int currentCapacity, int authoritativeVisibleSections) {
        if (currentCapacity <= 0) {
            throw new IllegalArgumentException("currentCapacity must be positive");
        }
        if (authoritativeVisibleSections < 0) {
            throw new IllegalArgumentException("authoritativeVisibleSections must not be negative");
        }
        return Math.max(currentCapacity, authoritativeVisibleSections);
    }

    private static int checkedIntAdd(int left, int right) {
        int result = left + right;
        if (((left ^ result) & (right ^ result)) < 0) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    private static long alignUp(long value, long alignment) {
        if (value <= 0L) {
            throw new IllegalArgumentException("value must be positive");
        }
        if (alignment <= 0L) {
            throw new IllegalArgumentException("alignment must be positive");
        }
        long remainder = value % alignment;
        if (remainder == 0L) {
            return value;
        }
        return checkedLongAdd(value, alignment - remainder);
    }

    private static long checkedLongAdd(long left, long right) {
        long result = left + right;
        if (((left ^ result) & (right ^ result)) < 0) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    private void retireAllSections(long safeAfterRevision) {
        for (Map.Entry<SectionKey, RtAccelerationStructure> entry : sections.entrySet()) {
            retireSectionBlas(entry.getKey(), safeAfterRevision, entry.getValue());
        }
    }

    private void retireSectionBlas(SectionKey key, long safeAfterRevision, RtAccelerationStructure blas) {
        Objects.requireNonNull(key, "key");
        retiredSectionBlases.add(new RetiredSectionBlas(key, safeAfterRevision, blas));
        retiredSectionBlasBytes += blas.storageBytes();
        peakRetiredSectionBlasBytes = Math.max(peakRetiredSectionBlasBytes, retiredSectionBlasBytes);
    }

    private void closeRetiredBlasesThrough(long protectedRevision) {
        RuntimeException failure = null;
        Iterator<RetiredSectionBlas> iterator = retiredSectionBlases.iterator();
        while (iterator.hasNext()) {
            RetiredSectionBlas retired = iterator.next();
            if (!retiredBlasIsReleasable(retired.safeAfterRevision(), protectedRevision)) {
                continue;
            }
            failure = closeRetiredSectionBlasCollecting(failure, retired);
            iterator.remove();
        }
        if (failure != null) {
            throw failure;
        }
    }

    public static boolean retiredBlasIsReleasable(long safeAfterRevision, long protectedRevision) {
        if (safeAfterRevision < 0L) {
            throw new IllegalArgumentException("safeAfterRevision must not be negative");
        }
        if (protectedRevision < 0L) {
            throw new IllegalArgumentException("protectedRevision must not be negative");
        }
        return safeAfterRevision <= protectedRevision;
    }

    private RuntimeException closeAllRetiredSectionBlasesCollecting(RuntimeException failure) {
        for (RetiredSectionBlas retired : retiredSectionBlases) {
            failure = closeRetiredSectionBlasCollecting(failure, retired);
        }
        retiredSectionBlases.clear();
        return failure;
    }

    private RuntimeException closeRetiredSectionBlasCollecting(RuntimeException failure, RetiredSectionBlas retired) {
        long storageBytes = retired.accelerationStructure().storageBytes();
        try {
            retired.accelerationStructure().close();
            retiredSectionBlasesClosed++;
            return failure;
        } catch (RuntimeException ex) {
            if (failure == null) {
                return ex;
            }
            failure.addSuppressed(ex);
            return failure;
        } finally {
            retiredSectionBlasBytes = Math.max(0L, retiredSectionBlasBytes - storageBytes);
        }
    }

    private void invalidatePendingAsyncBuild(SectionKey key) {
        boolean recordingMembershipChanged = false;
        boolean gpuMembershipChanged = false;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            if (pending.containsSection(key)) {
                firstFrontFlightRecorder.record(
                        "gpuBuildInvalidated",
                        key,
                        pending.sequence(),
                        desiredSectionContentRevisions.getOrDefault(key, -1L),
                        activeSectionContentRevisions.getOrDefault(key, -1L),
                        desiredSectionSourceFlags.getOrDefault(key, 0),
                        sections.containsKey(key),
                        false,
                        true
                );
            }
            gpuMembershipChanged |= pending.invalidate(key);
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            if (recording.containsSection(key)) {
                firstFrontFlightRecorder.record(
                        "cpuRecordingInvalidated",
                        key,
                        recording.sequence(),
                        desiredSectionContentRevisions.getOrDefault(key, -1L),
                        activeSectionContentRevisions.getOrDefault(key, -1L),
                        desiredSectionSourceFlags.getOrDefault(key, 0),
                        sections.containsKey(key),
                        false,
                        true
                );
            }
            recordingMembershipChanged |= recording.invalidate(key);
        }
        if (gpuMembershipChanged) {
            gpuInFlightMembershipRevision = Math.incrementExact(gpuInFlightMembershipRevision);
        }
        if (recordingMembershipChanged) {
            recordingMembershipRevision = Math.incrementExact(recordingMembershipRevision);
        }
        pendingBuildOwnership.invalidateAsync(key);
    }

    private void invalidatePendingAsyncBuilds() {
        boolean gpuMembershipChanged = false;
        boolean recordingMembershipChanged = false;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            gpuMembershipChanged |= pending.invalidateAll();
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            recordingMembershipChanged |= recording.invalidateAll();
        }
        if (gpuMembershipChanged) {
            gpuInFlightMembershipRevision = Math.incrementExact(gpuInFlightMembershipRevision);
        }
        if (recordingMembershipChanged) {
            recordingMembershipRevision = Math.incrementExact(recordingMembershipRevision);
        }
        pendingBuildOwnership.clearAsync();
    }

    private boolean hasAnyPendingSectionBuilds() {
        return !pendingBuilds.isEmpty() || pendingAsyncSectionBuildCount() > 0;
    }

    private int pendingSectionBuildCount() {
        return pendingBuilds.size() + pendingAsyncSectionBuildCount();
    }

    private long pendingSectionBuildTriangles() {
        return pendingBuilds.pendingTriangles() + pendingAsyncTriangleBuildCount();
    }

    private long pendingSectionBuildBytes() {
        return pendingBuilds.pendingBytes() + pendingAsyncBuildBytes();
    }

    private int pendingAsyncSectionBuildCount() {
        int sections = 0;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            sections += pending.activeSectionCount();
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            sections += recording.activeSectionCount();
        }
        return sections;
    }

    private long pendingAsyncTriangleBuildCount() {
        long triangles = 0L;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            triangles += pending.activeTriangleCount();
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            triangles += recording.activeTriangleCount();
        }
        return triangles;
    }

    private long pendingAsyncBuildBytes() {
        long bytes = 0L;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            bytes += pending.activeEstimatedBytes();
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            bytes += recording.activeEstimatedBytes();
        }
        return bytes;
    }

    private int pendingAsyncRetainedSectionCount() {
        int sections = 0;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            sections += pending.retainedSectionCount();
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            sections += recording.retainedSectionCount();
        }
        return sections;
    }

    private int pendingAsyncForegroundSectionCount() {
        int sections = 0;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            sections += pending.activePreferredSectionCount(buildPrioritySectionKeys);
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            sections += recording.activePreferredSectionCount(buildPrioritySectionKeys);
        }
        return sections;
    }

    private long pendingAsyncRetainedBuildBytes() {
        long bytes = 0L;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            bytes += pending.retainedEstimatedBytes();
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            bytes += recording.retainedEstimatedBytes();
        }
        return bytes;
    }

    private boolean hasPendingForegroundBuilds() {
        return hasPendingPriorityBuilds(buildPrioritySectionKeys);
    }

    private boolean hasPendingPriorityBuilds(Set<SectionKey> foregroundSectionKeys) {
        return pendingBuilds.hasPreferred(interactiveBuildPrioritySectionKeys)
                || pendingBuilds.hasPreferred(foregroundSectionKeys);
    }

    private boolean hasIncompleteForegroundCoverage() {
        if (authoritativeForegroundSectionKeys.isEmpty()) {
            return false;
        }
        for (SectionKey key : authoritativeForegroundSectionKeys) {
            if (!sections.containsKey(key)) {
                return true;
            }
        }
        return false;
    }

    synchronized boolean initialForegroundCoverageIncomplete() {
        return hasIncompleteForegroundCoverage();
    }

    synchronized boolean authoritativeViewEstablished() {
        return viewState.authoritative();
    }

    synchronized boolean authoritativeForegroundEstablished() {
        return !authoritativeForegroundSectionKeys.isEmpty();
    }

    public synchronized boolean boundFrontCoversAuthoritativeForeground(Set<SectionKey> boundSectionKeys) {
        return boundFrontCoversAuthoritativeForeground(
                authoritativeForegroundSectionKeys,
                hasIncompleteForegroundCoverage(),
                boundSectionKeys
        );
    }

    public synchronized void recordFirstFrontProgress(
            Set<SectionKey> boundSectionKeys,
            RtCore.RuntimeActivity runtimeActivity
    ) {
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        Objects.requireNonNull(runtimeActivity, "runtimeActivity");
        if (authoritativeForegroundSectionKeys.isEmpty()) {
            return;
        }
        int source = matchingKeyCount(authoritativeForegroundSectionKeys, sectionSourceMeshes.keySet());
        int queued = pendingBuilds.preferredCount(authoritativeForegroundSectionKeys);
        int recording = 0;
        for (PendingSectionBlasRecording pending : pendingAsyncRecordings) {
            recording += pending.activePreferredSectionCount(authoritativeForegroundSectionKeys);
        }
        int gpu = 0;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            gpu += pending.activePreferredSectionCount(authoritativeForegroundSectionKeys);
        }
        int active = matchingKeyCount(authoritativeForegroundSectionKeys, sections.keySet());
        int bound = matchingKeyCount(authoritativeForegroundSectionKeys, boundSectionKeys);
        boolean complete = boundFrontCoversAuthoritativeForeground(boundSectionKeys);
        firstFrontFlightRecorder.recordProgress(
                viewState.revision(),
                authoritativeForegroundSectionKeys.size(),
                source,
                queued,
                recording,
                gpu,
                active,
                bound
        );
        if (complete) {
            firstFrontFlightRecorder.dumpOnce(authoritativeForegroundSectionKeys);
        }
        long signature = source;
        signature = signature * 31L + queued;
        signature = signature * 31L + recording;
        signature = signature * 31L + gpu;
        signature = signature * 31L + active;
        signature = signature * 31L + bound;
        if (signature == lastFirstFrontProgressSignature) {
            return;
        }
        lastFirstFrontProgressSignature = signature;
        /*
         * The progress vector is deliberately sampled in memory on every
         * native accept so a missing section remains attributable.  Writing a
         * full line for every one-section delta, however, turns a large 32
         * chunk successor into a logger benchmark.  Smoke needs periodic
         * convergence proof plus every completion transition; the detailed
         * recent per-section chain remains in RtSceneCausalityRecorder's bounded
         * ring, while exact stage totals survive overwrite until the terminal
         * smoke edge.
         */
        if (!RtTakeoverTimeline.edgeLoggingEnabled()) {
            return;
        }
        long now = System.nanoTime();
        boolean completionChanged = complete != lastFirstFrontProgressComplete;
        if (!completionChanged && now < nextFirstFrontProgressLogNanos) {
            return;
        }
        lastFirstFrontProgressComplete = complete;
        nextFirstFrontProgressLogNanos = now + 1_000_000_000L;
        MCVulkanRT.LOGGER.info(
                "rt first-front progress: T={}ms, viewRevision={}, required={}, source={}, queued={}, recording={}, gpuInFlight={}, active={}, bound={}, complete={}, frameSubmitted={}, frameCompleted={}, framePending={}, framePendingAgeMs={}",
                RtTakeoverTimeline.elapsedMillis(),
                viewState.revision(),
                authoritativeForegroundSectionKeys.size(),
                source,
                queued,
                recording,
                gpu,
                active,
                bound,
                complete,
                runtimeActivity.frameDispatches(),
                runtimeActivity.latestCompletedFrameDispatch(),
                runtimeActivity.pendingFrame(),
                runtimeActivity.pendingFrameAgeMillis()
        );
    }

    private static int matchingKeyCount(Set<SectionKey> required, Collection<SectionKey> available) {
        int matches = 0;
        for (SectionKey key : required) {
            if (available.contains(key)) {
                matches++;
            }
        }
        return matches;
    }

    public static boolean boundFrontCoversAuthoritativeForeground(
            Set<SectionKey> authoritativeForegroundSectionKeys,
            boolean foregroundCoverageIncomplete,
            Set<SectionKey> boundSectionKeys
    ) {
        Objects.requireNonNull(authoritativeForegroundSectionKeys, "authoritativeForegroundSectionKeys");
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        return !authoritativeForegroundSectionKeys.isEmpty()
                && !foregroundCoverageIncomplete
                && boundSectionKeys.containsAll(authoritativeForegroundSectionKeys);
    }

    public static Set<SectionKey> provisionalBuildPriorityKeys(
            boolean authoritativeForegroundEstablished,
            Set<SectionKey> currentPriorityKeys,
            Collection<SectionKey> incomingMeshKeys
    ) {
        Objects.requireNonNull(currentPriorityKeys, "currentPriorityKeys");
        Objects.requireNonNull(incomingMeshKeys, "incomingMeshKeys");
        if (authoritativeForegroundEstablished || !currentPriorityKeys.isEmpty() || incomingMeshKeys.isEmpty()) {
            return currentPriorityKeys;
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(incomingMeshKeys));
    }

    private boolean asyncBuildCapacityAvailable(boolean foregroundPending) {
        boolean totalCapacityAvailable = pendingAsyncBuilds.size() + pendingAsyncRecordings.size()
                < effectiveMaxAsyncBuildsInFlight
                && pendingAsyncRetainedSectionCount() < maxAsyncBuildSectionsInFlight
                && pendingAsyncRetainedBuildBytes() < maxAsyncBuildBytesInFlight;
        if (foregroundPending || !totalCapacityAvailable) {
            return totalCapacityAvailable;
        }
        return pendingBackgroundBuildBatchCount() < backgroundBatchCapacity(effectiveMaxAsyncBuildsInFlight)
                && pendingBackgroundRetainedSectionCount()
                < backgroundCapacity(maxAsyncBuildSectionsInFlight)
                && pendingBackgroundRetainedBuildBytes()
                < backgroundCapacity(maxAsyncBuildBytesInFlight);
    }

    public static int backgroundCapacity(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        return Math.max(1, capacity / BACKGROUND_ASYNC_BUILD_CAPACITY_DIVISOR);
    }

    public static int remainingBackgroundCapacity(int capacity, int retained) {
        if (retained < 0) {
            throw new IllegalArgumentException("retained capacity must not be negative");
        }
        return Math.max(0, backgroundCapacity(capacity) - retained);
    }

    public static int effectiveSubmissionWindow(int configuredCapacity, int orderedQueueCount) {
        if (configuredCapacity <= 0) {
            throw new IllegalArgumentException("configuredCapacity must be positive");
        }
        if (orderedQueueCount <= 0) {
            throw new IllegalArgumentException("orderedQueueCount must be positive");
        }
        /*
         * Command buffers are recorded from the dedicated section-BLAS pool and
         * every vkQueueSubmit remains serialized by QueueSubmitLock. The physical
         * queue count limits driver submission concurrency, not the number of
         * independently recorded foreground batches retained in the ordered lane.
         */
        return configuredCapacity;
    }

    public static int backgroundBatchCapacity(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        /* Two 32-section batches exactly cover one immutable successor delta. */
        return Math.min(2, backgroundCapacity(capacity));
    }

    public static long backgroundCapacity(long capacity) {
        if (capacity <= 0L) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        return Math.max(1L, capacity / BACKGROUND_ASYNC_BUILD_CAPACITY_DIVISOR);
    }

    public static long remainingBackgroundCapacity(long capacity, long retained) {
        if (retained < 0L) {
            throw new IllegalArgumentException("retained capacity must not be negative");
        }
        return Math.max(0L, backgroundCapacity(capacity) - retained);
    }

    private int pendingBackgroundBuildBatchCount() {
        int batches = 0;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            if (pending.backgroundAdmission()) {
                batches++;
            }
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            if (recording.backgroundAdmission()) {
                batches++;
            }
        }
        return batches;
    }

    private int pendingBackgroundRetainedSectionCount() {
        int sections = 0;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            if (pending.backgroundAdmission()) {
                sections += pending.retainedSectionCount();
            }
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            if (recording.backgroundAdmission()) {
                sections += recording.retainedSectionCount();
            }
        }
        return sections;
    }

    private long pendingBackgroundRetainedBuildBytes() {
        long bytes = 0L;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            if (pending.backgroundAdmission()) {
                bytes += pending.retainedEstimatedBytes();
            }
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            if (recording.backgroundAdmission()) {
                bytes += recording.retainedEstimatedBytes();
            }
        }
        return bytes;
    }

    private RuntimeException closePendingAsyncBuildCollecting(RuntimeException failure) {
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            asyncBuildCloseWaits++;
            try {
                recording.close();
            } catch (RuntimeException ex) {
                if (failure == null) {
                    failure = ex;
                } else {
                    failure.addSuppressed(ex);
                }
            }
        }
        if (!pendingAsyncRecordings.isEmpty()) {
            recordingMembershipRevision = Math.incrementExact(recordingMembershipRevision);
        }
        pendingAsyncRecordings.clear();
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            asyncBuildCloseWaits++;
            try {
                pending.close();
            } catch (RuntimeException ex) {
                if (failure == null) {
                    failure = ex;
                } else {
                    failure.addSuppressed(ex);
                }
            }
        }
        if (!pendingAsyncBuilds.isEmpty()) {
            gpuInFlightMembershipRevision = Math.incrementExact(gpuInFlightMembershipRevision);
        }
        pendingAsyncBuilds.clear();
        pendingBuildOwnership.clearAsync();
        return failure;
    }

    private static RuntimeException appendFailure(RuntimeException failure, RuntimeException next) {
        if (failure == null) {
            return next;
        }
        failure.addSuppressed(next);
        return failure;
    }

    public static final class AdaptiveBuildBudget {
        private final RtBlasBuildBudgetController controller;

        public AdaptiveBuildBudget(
                int maxBuilds,
                long maxTriangles,
                int minBuilds,
                long minTriangles,
                long targetNanos,
                long highNanos
        ) {
            this.controller = new RtBlasBuildBudgetController(
                    maxBuilds,
                    maxTriangles,
                    minBuilds,
                    minTriangles,
                    targetNanos,
                    highNanos
            );
        }

        public Limits currentLimits() {
            RtBlasBuildBudgetController.Limits limits = controller.currentLimits();
            return new Limits(limits.maxBuilds(), limits.maxTriangles());
        }

        public void recordBuild(long elapsedNanos, boolean hasBacklog) {
            controller.recordBuild(elapsedNanos, hasBacklog);
        }

        public void recordIdle(boolean hasBacklog) {
            controller.recordIdle(hasBacklog);
        }

        public record Limits(int maxBuilds, long maxTriangles) {
            public Limits {
                if (maxBuilds <= 0) {
                    throw new IllegalArgumentException("maxBuilds must be positive");
                }
                if (maxTriangles <= 0L) {
                    throw new IllegalArgumentException("maxTriangles must be positive");
                }
            }
        }
    }

    private RuntimeException closeAllSectionsCollecting(RuntimeException failure) {
        for (Map.Entry<SectionKey, RtAccelerationStructure> entry : sections.entrySet()) {
            try {
                entry.getValue().close();
            } catch (RuntimeException ex) {
                RuntimeException wrapped = new IllegalStateException("failed to close section BLAS: " + entry.getKey(), ex);
                if (failure == null) {
                    failure = wrapped;
                } else {
                    failure.addSuppressed(wrapped);
                }
            }
        }
        return failure;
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
            long parsed = Long.parseLong(value);
            return parsed > 0L ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static final class PendingSectionBlasBuild implements AutoCloseable {
        private final RtAccelerationStructure.SectionBlasBuildSubmission submission;
        private final boolean backgroundAdmission;
        private final long sequence;
        private boolean foregroundSubmission;
        private final Map<SectionKey, PendingSection> sections = new LinkedHashMap<>();
        private long retainedEstimatedBytes;
        private long activeTriangleCount;
        private long activeEstimatedBytes;
        private List<RtAccelerationStructure.SectionBlasBuildResult> completedResults = List.of();
        private int nextCompletedResultIndex;
        private boolean closed;

        private PendingSectionBlasBuild(
                RtAccelerationStructure.SectionBlasBuildSubmission submission,
                List<SectionTriangleMesh> meshes,
                Map<SectionKey, Long> contentRevisions,
                Map<SectionKey, Integer> sourceFlags,
                Map<SectionKey, RtSceneMaterialTable.SectionMaterial> materials,
                boolean backgroundAdmission,
                boolean foregroundSubmission,
                long sequence
        ) {
            this.submission = Objects.requireNonNull(submission, "submission");
            this.backgroundAdmission = backgroundAdmission;
            this.foregroundSubmission = foregroundSubmission;
            this.sequence = sequence;
            Objects.requireNonNull(meshes, "meshes");
            Objects.requireNonNull(contentRevisions, "contentRevisions");
            Objects.requireNonNull(sourceFlags, "sourceFlags");
            Objects.requireNonNull(materials, "materials");
            for (SectionTriangleMesh mesh : meshes) {
                Objects.requireNonNull(mesh, "mesh");
                PendingSection previous = sections.put(
                        mesh.key(),
                        new PendingSection(
                                mesh,
                                true,
                                Objects.requireNonNull(contentRevisions.get(mesh.key()), "content revision"),
                                Objects.requireNonNull(sourceFlags.get(mesh.key()), "source flags"),
                                Objects.requireNonNull(materials.get(mesh.key()), "source material")
                        )
                );
                if (previous != null) {
                    activeTriangleCount -= previous.triangleCount();
                    activeEstimatedBytes -= previous.estimatedBytes();
                    retainedEstimatedBytes -= previous.estimatedBytes();
                }
                activeTriangleCount += mesh.triangleCount();
                activeEstimatedBytes += mesh.estimatedBytes();
                retainedEstimatedBytes += mesh.estimatedBytes();
            }
            if (sections.isEmpty()) {
                throw new IllegalArgumentException("pending async BLAS build must contain sections");
            }
        }

        private RtAccelerationStructure.SectionBlasBuildSubmission submission() {
            return submission;
        }

        private boolean foregroundSubmission() {
            return foregroundSubmission;
        }

        private boolean backgroundAdmission() {
            return backgroundAdmission;
        }

        private void boostPriority() {
            foregroundSubmission = true;
        }

        private void complete(RtAccelerationStructure.CompletedSectionBlasBuild completed) {
            Objects.requireNonNull(completed, "completed");
            if (!completedResults.isEmpty() || nextCompletedResultIndex != 0) {
                throw new IllegalStateException("completed async BLAS results were already attached");
            }
            completedResults = completed.results();
            if (completedResults.isEmpty()) {
                throw new IllegalStateException("completed async BLAS build did not contain results");
            }
        }

        private boolean hasCompletedResults() {
            return nextCompletedResultIndex < completedResults.size();
        }

        private RtAccelerationStructure.SectionBlasBuildResult nextCompletedResult() {
            if (!hasCompletedResults()) {
                throw new IllegalStateException("no completed async BLAS result is available");
            }
            return completedResults.get(nextCompletedResultIndex);
        }

        private void markCompletedResultApplied(SectionKey key) {
            Objects.requireNonNull(key, "key");
            if (!hasCompletedResults()) {
                throw new IllegalStateException("cannot consume an unavailable async BLAS result");
            }
            PendingSection section = sections.remove(key);
            if (section != null) {
                retainedEstimatedBytes -= section.estimatedBytes();
                if (section.active()) {
                    activeTriangleCount -= section.triangleCount();
                    activeEstimatedBytes -= section.estimatedBytes();
                }
            }
            nextCompletedResultIndex++;
        }

        private boolean invalidate(SectionKey key) {
            PendingSection section = sections.get(Objects.requireNonNull(key, "key"));
            if (section == null || !section.active()) {
                return false;
            }
            sections.put(key, section.invalidated());
            activeTriangleCount -= section.triangleCount();
            activeEstimatedBytes -= section.estimatedBytes();
            return true;
        }

        private boolean invalidateAll() {
            if (activeTriangleCount == 0L) {
                return false;
            }
            for (Map.Entry<SectionKey, PendingSection> entry : sections.entrySet()) {
                PendingSection section = entry.getValue();
                if (section.active()) {
                    entry.setValue(section.invalidated());
                }
            }
            activeTriangleCount = 0L;
            activeEstimatedBytes = 0L;
            return true;
        }

        private boolean resultWasInvalidated(SectionKey key) {
            PendingSection section = sections.get(Objects.requireNonNull(key, "key"));
            return section == null || !section.active();
        }

        private long sequence() {
            return sequence;
        }

        private boolean containsSection(SectionKey key) {
            return sections.containsKey(Objects.requireNonNull(key, "key"));
        }

        private long contentRevision(SectionKey key) {
            PendingSection section = sections.get(Objects.requireNonNull(key, "key"));
            if (section == null) {
                throw new IllegalStateException("missing pending BLAS content revision for " + key);
            }
            return section.contentRevision();
        }

        private RtSceneMaterialTable.SectionMaterial material(SectionKey key) {
            PendingSection section = sections.get(Objects.requireNonNull(key, "key"));
            if (section == null) {
                throw new IllegalStateException("missing pending BLAS material for " + key);
            }
            return section.material();
        }

        private int retainedSectionCount() {
            return sections.size();
        }

        private long retainedEstimatedBytes() {
            return retainedEstimatedBytes;
        }

        private int activeSectionCount() {
            int activeSections = 0;
            for (PendingSection section : sections.values()) {
                if (section.active()) {
                    activeSections++;
                }
            }
            return activeSections;
        }

        private int activePreferredSectionCount(Set<SectionKey> preferredSectionKeys) {
            Objects.requireNonNull(preferredSectionKeys, "preferredSectionKeys");
            int activeSections = 0;
            for (Map.Entry<SectionKey, PendingSection> entry : sections.entrySet()) {
                if (entry.getValue().active() && preferredSectionKeys.contains(entry.getKey())) {
                    activeSections++;
                }
            }
            return activeSections;
        }

        private void addActiveKeysTo(Set<SectionKey> target) {
            Objects.requireNonNull(target, "target");
            for (Map.Entry<SectionKey, PendingSection> entry : sections.entrySet()) {
                if (entry.getValue().active()) {
                    target.add(entry.getKey());
                }
            }
        }

        private void recordGpuSubmitted(Set<SectionKey> preferredSectionKeys) {
            recordEdge("gpuSubmitted", preferredSectionKeys, 0L);
        }

        private void recordGpuCompleted(Set<SectionKey> preferredSectionKeys, long elapsedNanos) {
            recordEdge("gpuCompleted", preferredSectionKeys, elapsedNanos);
        }

        private void recordApplied(Set<SectionKey> preferredSectionKeys) {
            recordEdge("applied", preferredSectionKeys, 0L);
        }

        private void recordEdge(String edge, Set<SectionKey> preferredSectionKeys, long elapsedNanos) {
            if (!RtTakeoverTimeline.verboseIoEnabled()) {
                return;
            }
            int foregroundSections = activePreferredSectionCount(preferredSectionKeys);
            if (!foregroundSubmission && foregroundSections == 0) {
                return;
            }
            MCVulkanRT.LOGGER.info(
                    "rt section BLAS lifecycle: T={}ms, sequence={}, edge={}, activeSections={}, foregroundSections={}, elapsedMs={}",
                    RtTakeoverTimeline.elapsedMillis(),
                    sequence,
                    edge,
                    activeSectionCount(),
                    foregroundSections,
                    elapsedNanos / 1_000_000L
            );
        }

        private long activeTriangleCount() {
            return activeTriangleCount;
        }

        private long activeEstimatedBytes() {
            return activeEstimatedBytes;
        }

        private List<SectionTriangleMesh> meshes() {
            List<SectionTriangleMesh> meshes = new ArrayList<>(sections.size());
            for (PendingSection section : sections.values()) {
                meshes.add(section.mesh());
            }
            return meshes;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            RuntimeException failure = null;
            try {
                submission.close();
            } catch (RuntimeException ex) {
                failure = ex;
            }
            for (int index = completedResults.size() - 1; index >= nextCompletedResultIndex; index--) {
                try {
                    completedResults.get(index).blas().close();
                } catch (RuntimeException ex) {
                    if (failure == null) {
                        failure = ex;
                    } else {
                        failure.addSuppressed(ex);
                    }
                }
            }
            completedResults = List.of();
            nextCompletedResultIndex = 0;
            sections.clear();
            retainedEstimatedBytes = 0L;
            activeTriangleCount = 0L;
            activeEstimatedBytes = 0L;
            if (failure != null) {
                throw failure;
            }
        }

        private record PendingSection(
                SectionTriangleMesh mesh,
                boolean active,
                long contentRevision,
                int sourceFlags,
                RtSceneMaterialTable.SectionMaterial material
        ) {
            private PendingSection {
                mesh = Objects.requireNonNull(mesh, "mesh");
                material = Objects.requireNonNull(material, "material");
                if (contentRevision < 0L) {
                    throw new IllegalArgumentException("pending BLAS content revision must be non-negative");
                }
                if (mesh.triangleCount() <= 0L) {
                    throw new IllegalArgumentException("pending async BLAS section triangle count must be positive");
                }
                if (mesh.estimatedBytes() <= 0L) {
                    throw new IllegalArgumentException("pending async BLAS section byte count must be positive");
                }
            }

            private long triangleCount() {
                return mesh.triangleCount();
            }

            private long estimatedBytes() {
                return mesh.estimatedBytes();
            }

            private PendingSection invalidated() {
                return active ? new PendingSection(mesh, false, contentRevision, sourceFlags, material) : this;
            }
        }
    }

    private static final class PendingSectionBlasRecording implements AutoCloseable {
        private final List<SectionTriangleMesh> meshes;
        private final Map<SectionKey, Long> contentRevisions;
        private final Map<SectionKey, Integer> sourceFlags;
        private final Map<SectionKey, RtSceneMaterialTable.SectionMaterial> materials;
        private final boolean backgroundAdmission;
        private final long sequence;
        private boolean foregroundSubmission;
        private final Set<SectionKey> invalidatedKeys = new HashSet<>();
        private Future<SubmittedSectionBlasBuild> future;
        private long lastClassificationViewRevision = Long.MIN_VALUE;
        private long lastDecisionSignature = Long.MIN_VALUE;
        private boolean invalidatedAll;
        private boolean closed;

        private PendingSectionBlasRecording(
                List<SectionTriangleMesh> meshes,
                Map<SectionKey, Long> contentRevisions,
                Map<SectionKey, Integer> sourceFlags,
                Map<SectionKey, RtSceneMaterialTable.SectionMaterial> materials,
                boolean foregroundSubmission,
                long sequence
        ) {
            this.meshes = List.copyOf(Objects.requireNonNull(meshes, "meshes"));
            this.contentRevisions = Map.copyOf(Objects.requireNonNull(contentRevisions, "contentRevisions"));
            this.sourceFlags = Map.copyOf(Objects.requireNonNull(sourceFlags, "sourceFlags"));
            this.materials = Map.copyOf(Objects.requireNonNull(materials, "materials"));
            this.backgroundAdmission = !foregroundSubmission;
            this.foregroundSubmission = foregroundSubmission;
            this.sequence = sequence;
            if (this.meshes.isEmpty()) {
                throw new IllegalArgumentException("pending async BLAS recording must contain sections");
            }
            Set<SectionKey> meshKeys = new HashSet<>();
            for (SectionTriangleMesh mesh : this.meshes) {
                meshKeys.add(mesh.key());
            }
            if (!contentRevisions.keySet().equals(meshKeys)
                    || !sourceFlags.keySet().equals(meshKeys)
                    || !materials.keySet().equals(meshKeys)) {
                throw new IllegalArgumentException("pending BLAS generation metadata must cover every mesh");
            }
        }

        private Map<SectionKey, Long> contentRevisions() {
            return contentRevisions;
        }

        private Map<SectionKey, Integer> sourceFlags() {
            return sourceFlags;
        }

        private Map<SectionKey, RtSceneMaterialTable.SectionMaterial> materials() {
            return materials;
        }

        private void start(Future<SubmittedSectionBlasBuild> future) {
            if (this.future != null) {
                throw new IllegalStateException("pending async BLAS recording is already started");
            }
            this.future = Objects.requireNonNull(future, "future");
        }

        private List<SectionTriangleMesh> meshes() {
            return meshes;
        }

        private long sequence() {
            return sequence;
        }

        private boolean containsSection(SectionKey key) {
            Objects.requireNonNull(key, "key");
            for (SectionTriangleMesh mesh : meshes) {
                if (mesh.key().equals(key)) {
                    return true;
                }
            }
            return false;
        }

        private boolean foregroundSubmission() {
            return foregroundSubmission;
        }

        private boolean backgroundAdmission() {
            return backgroundAdmission;
        }

        private void recordCreated(long viewRevision, Set<SectionKey> preferredSectionKeys) {
            if (!RtTakeoverTimeline.verboseIoEnabled()) {
                return;
            }
            MCVulkanRT.LOGGER.info(
                    "rt section BLAS recording created: T={}ms, sequence={}, sections={}, activeSections={}, sectionKeyFingerprint=0x{}, activeKeys={}, foregroundAtAdmission={}, viewRevision={}, frozenKeys={}, frozenKeyFingerprint=0x{}, matchedFrozenSections={}",
                    RtTakeoverTimeline.elapsedMillis(),
                    sequence,
                    meshes.size(),
                    activeSectionCount(),
                    Long.toUnsignedString(activeKeyFingerprint(), 16),
                    activeDiagnosticKeys(),
                    foregroundSubmission,
                    viewRevision,
                    preferredSectionKeys.size(),
                    Long.toUnsignedString(keyFingerprint(preferredSectionKeys), 16),
                    activePreferredSectionCount(preferredSectionKeys)
            );
        }

        private List<SectionKey> activeDiagnosticKeys() {
            List<SectionKey> keys = new ArrayList<>();
            if (invalidatedAll) {
                return List.of();
            }
            for (SectionTriangleMesh mesh : meshes) {
                if (!invalidatedKeys.contains(mesh.key())) {
                    keys.add(mesh.key());
                }
                if (keys.size() >= 32) {
                    break;
                }
            }
            return List.copyOf(keys);
        }

        private void recordCpuCompleted(long elapsedNanos, Set<SectionKey> preferredSectionKeys) {
            if (!RtTakeoverTimeline.verboseIoEnabled()) {
                return;
            }
            int foregroundSections = activePreferredSectionCount(preferredSectionKeys);
            if (!foregroundSubmission && foregroundSections == 0) {
                return;
            }
            MCVulkanRT.LOGGER.info(
                    "rt section BLAS lifecycle: T={}ms, sequence={}, edge=cpuRecorded, activeSections={}, foregroundSections={}, elapsedMs={}",
                    RtTakeoverTimeline.elapsedMillis(),
                    sequence,
                    activeSectionCount(),
                    foregroundSections,
                    elapsedNanos / 1_000_000L
            );
        }

        private void recordViewClassification(
                long viewRevision,
                Set<SectionKey> preferredSectionKeys,
                int matchingSections
        ) {
            if (!RtTakeoverTimeline.verboseIoEnabled()) {
                return;
            }
            if (lastClassificationViewRevision == viewRevision) {
                return;
            }
            lastClassificationViewRevision = viewRevision;
            MCVulkanRT.LOGGER.info(
                    "rt section BLAS recording classified: sequence={}, viewRevision={}, sections={}, activeSections={}, invalidatedSections={}, sectionKeyFingerprint=0x{}, frozenKeys={}, frozenKeyFingerprint=0x{}, matchedFrozenSections={}, foregroundAtAdmission={}, foregroundNow={}",
                    sequence,
                    viewRevision,
                    meshes.size(),
                    activeSectionCount(),
                    meshes.size() - activeSectionCount(),
                    Long.toUnsignedString(activeKeyFingerprint(), 16),
                    preferredSectionKeys.size(),
                    Long.toUnsignedString(keyFingerprint(preferredSectionKeys), 16),
                    matchingSections,
                    !backgroundAdmission,
                    foregroundSubmission || matchingSections > 0
            );
        }

        private void recordSubmissionDecision(
                long viewRevision,
                Set<SectionKey> preferredSectionKeys,
                boolean authoritativeViewEstablished,
                boolean foregroundCoverageIncomplete,
                boolean firstWorldFrontPending,
                int matchingSections,
                boolean submit
        ) {
            if (!RtTakeoverTimeline.verboseIoEnabled()) {
                return;
            }
            long signature = viewRevision << 4;
            signature ^= authoritativeViewEstablished ? 1L : 0L;
            signature ^= foregroundCoverageIncomplete ? 2L : 0L;
            signature ^= firstWorldFrontPending ? 4L : 0L;
            signature ^= submit ? 8L : 0L;
            if (!submit && lastDecisionSignature == signature) {
                return;
            }
            lastDecisionSignature = signature;
            MCVulkanRT.LOGGER.info(
                    "rt section BLAS recording decision: sequence={}, decision={}, viewRevision={}, authoritativeView={}, foregroundCoverageIncomplete={}, firstWorldFrontPending={}, sections={}, activeSections={}, invalidatedSections={}, sectionKeyFingerprint=0x{}, frozenKeys={}, frozenKeyFingerprint=0x{}, matchedFrozenSections={}, foregroundAtAdmission={}, foregroundNow={}",
                    sequence,
                    submit ? "submit" : "defer",
                    viewRevision,
                    authoritativeViewEstablished,
                    foregroundCoverageIncomplete,
                    firstWorldFrontPending,
                    meshes.size(),
                    activeSectionCount(),
                    meshes.size() - activeSectionCount(),
                    Long.toUnsignedString(activeKeyFingerprint(), 16),
                    preferredSectionKeys.size(),
                    Long.toUnsignedString(keyFingerprint(preferredSectionKeys), 16),
                    matchingSections,
                    !backgroundAdmission,
                    foregroundSubmission
            );
        }

        private long activeKeyFingerprint() {
            long fingerprint = 0L;
            if (invalidatedAll) {
                return fingerprint;
            }
            for (SectionTriangleMesh mesh : meshes) {
                if (!invalidatedKeys.contains(mesh.key())) {
                    fingerprint ^= fingerprint(mesh.key());
                }
            }
            return fingerprint;
        }

        private static long keyFingerprint(Set<SectionKey> keys) {
            long fingerprint = 0L;
            for (SectionKey key : keys) {
                fingerprint ^= fingerprint(key);
            }
            return fingerprint;
        }

        private static long fingerprint(SectionKey key) {
            long value = Integer.toUnsignedLong(key.x()) * 0x9E3779B185EBCA87L;
            value ^= Integer.toUnsignedLong(key.y()) * 0xC2B2AE3D27D4EB4FL;
            value ^= Integer.toUnsignedLong(key.z()) * 0x165667B19E3779F9L;
            value ^= value >>> 30;
            value *= 0xBF58476D1CE4E5B9L;
            value ^= value >>> 27;
            value *= 0x94D049BB133111EBL;
            return value ^ value >>> 31;
        }

        private void boostPriority(ThreadPoolExecutor executor) {
            Objects.requireNonNull(executor, "executor");
            if (foregroundSubmission) {
                return;
            }
            foregroundSubmission = true;
            if (future instanceof PrioritizedBuildTask task
                    && executor.getQueue().remove(task)) {
                task.boostPriority();
                executor.execute(task);
            } else if (future instanceof PrioritizedBuildTask task) {
                task.boostPriority();
            }
        }

        private boolean isDone() {
            return future != null && future.isDone();
        }

        private SubmittedSectionBlasBuild complete() {
            if (future == null) {
                throw new IllegalStateException("pending async BLAS recording was not started");
            }
            try {
                return future.get();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while completing async BLAS recording", ex);
            } catch (CancellationException ex) {
                throw new IllegalStateException("async BLAS recording was cancelled", ex);
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("async BLAS recording failed", cause);
            }
        }

        private boolean invalidate(SectionKey key) {
            Objects.requireNonNull(key, "key");
            if (invalidatedAll || !containsSection(key)) {
                return false;
            }
            return invalidatedKeys.add(key);
        }

        private boolean invalidateAll() {
            if (activeSectionCount() == 0) {
                return false;
            }
            invalidatedAll = true;
            invalidatedKeys.clear();
            return true;
        }

        private void applyInvalidations(PendingSectionBlasBuild pending) {
            if (invalidatedAll) {
                pending.invalidateAll();
                return;
            }
            for (SectionKey key : invalidatedKeys) {
                pending.invalidate(key);
            }
        }

        private int activeSectionCount() {
            if (invalidatedAll) {
                return 0;
            }
            int active = 0;
            for (SectionTriangleMesh mesh : meshes) {
                if (!invalidatedKeys.contains(mesh.key())) {
                    active++;
                }
            }
            return active;
        }

        private int activePreferredSectionCount(Set<SectionKey> preferredSectionKeys) {
            Objects.requireNonNull(preferredSectionKeys, "preferredSectionKeys");
            if (invalidatedAll) {
                return 0;
            }
            int active = 0;
            for (SectionTriangleMesh mesh : meshes) {
                if (!invalidatedKeys.contains(mesh.key()) && preferredSectionKeys.contains(mesh.key())) {
                    active++;
                }
            }
            return active;
        }

        private void addActiveKeysTo(Set<SectionKey> target) {
            Objects.requireNonNull(target, "target");
            if (invalidatedAll) {
                return;
            }
            for (SectionTriangleMesh mesh : meshes) {
                if (!invalidatedKeys.contains(mesh.key())) {
                    target.add(mesh.key());
                }
            }
        }

        private long activeTriangleCount() {
            if (invalidatedAll) {
                return 0L;
            }
            long triangles = 0L;
            for (SectionTriangleMesh mesh : meshes) {
                if (!invalidatedKeys.contains(mesh.key())) {
                    triangles += mesh.triangleCount();
                }
            }
            return triangles;
        }

        private long activeEstimatedBytes() {
            if (invalidatedAll) {
                return 0L;
            }
            long bytes = 0L;
            for (SectionTriangleMesh mesh : meshes) {
                if (!invalidatedKeys.contains(mesh.key())) {
                    bytes += mesh.estimatedBytes();
                }
            }
            return bytes;
        }

        private int retainedSectionCount() {
            return meshes.size();
        }

        private long retainedEstimatedBytes() {
            long bytes = 0L;
            for (SectionTriangleMesh mesh : meshes) {
                bytes += mesh.estimatedBytes();
            }
            return bytes;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (future == null) {
                return;
            }
            future.cancel(false);
            if (future.isCancelled()) {
                return;
            }
            SubmittedSectionBlasBuild submitted = complete();
            submitted.recorded().close();
        }
    }

    static final class NativeTerrainOwnershipCache {
        private RtCore.NativeTerrainOwnership snapshot;
        private long sourceRevision = -1L;
        private long queuedRevision = -1L;
        private long recordingRevision = -1L;
        private long gpuRevision = -1L;
        private long activeRevision = -1L;
        private long boundRevision = Long.MIN_VALUE;
        private long authorityRevision = -1L;

        boolean isCurrent(
                long nextSourceRevision,
                long nextQueuedRevision,
                long nextRecordingRevision,
                long nextGpuRevision,
                long nextActiveRevision,
                long nextBoundRevision,
                long nextAuthorityRevision
        ) {
            return snapshot != null
                    && sourceRevision == nextSourceRevision
                    && queuedRevision == nextQueuedRevision
                    && recordingRevision == nextRecordingRevision
                    && gpuRevision == nextGpuRevision
                    && activeRevision == nextActiveRevision
                    && boundRevision == nextBoundRevision
                    && authorityRevision == nextAuthorityRevision;
        }

        void publish(
                RtCore.NativeTerrainOwnership nextSnapshot,
                long nextSourceRevision,
                long nextQueuedRevision,
                long nextRecordingRevision,
                long nextGpuRevision,
                long nextActiveRevision,
                long nextBoundRevision,
                long nextAuthorityRevision
        ) {
            snapshot = Objects.requireNonNull(nextSnapshot, "nextSnapshot");
            sourceRevision = nextSourceRevision;
            queuedRevision = nextQueuedRevision;
            recordingRevision = nextRecordingRevision;
            gpuRevision = nextGpuRevision;
            activeRevision = nextActiveRevision;
            boundRevision = nextBoundRevision;
            authorityRevision = nextAuthorityRevision;
        }

        RtCore.NativeTerrainOwnership snapshot() {
            return Objects.requireNonNull(snapshot, "snapshot");
        }
    }

    private record SubmittedSectionBlasBuild(
            RtAccelerationStructure.RecordedSectionBlasBuild recorded,
            long submitElapsedNanos
    ) {
        private SubmittedSectionBlasBuild {
            recorded = Objects.requireNonNull(recorded, "recorded");
            if (submitElapsedNanos < 0L) {
                throw new IllegalArgumentException("async BLAS submit elapsed time must not be negative");
            }
        }
    }

    private static ThreadPoolExecutor createBuildSubmissionExecutor() {
        return new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new PriorityBlockingQueue<>(),
                runnable -> {
                    Thread thread = new Thread(runnable, "MCVulkanRT-SectionBlasSubmit");
                    thread.setDaemon(true);
                    thread.setPriority(Thread.NORM_PRIORITY - 1);
                    return thread;
                }
        );
    }

    private static final class PrioritizedBuildTask
            extends FutureTask<SubmittedSectionBlasBuild>
            implements Comparable<PrioritizedBuildTask> {
        private volatile boolean foreground;
        private final long sequence;

        private PrioritizedBuildTask(
                boolean foreground,
                long sequence,
                Callable<SubmittedSectionBlasBuild> callable
        ) {
            super(Objects.requireNonNull(callable, "callable"));
            if (sequence < 0L) {
                throw new IllegalArgumentException("build submission sequence must not be negative");
            }
            this.foreground = foreground;
            this.sequence = sequence;
        }

        @Override
        public int compareTo(PrioritizedBuildTask other) {
            Objects.requireNonNull(other, "other");
            return compareBuildSubmissionPriority(foreground, sequence, other.foreground, other.sequence);
        }

        private void boostPriority() {
            foreground = true;
        }
    }

    public static int compareBuildSubmissionPriority(
            boolean leftForeground,
            long leftSequence,
            boolean rightForeground,
            long rightSequence
    ) {
        if (leftSequence < 0L || rightSequence < 0L) {
            throw new IllegalArgumentException("build submission sequences must not be negative");
        }
        int priorityOrder = Boolean.compare(rightForeground, leftForeground);
        return priorityOrder != 0 ? priorityOrder : Long.compare(leftSequence, rightSequence);
    }

    /** Compatibility facade; production and tests share one queue implementation. */
    public static final class PendingBuildQueue extends RtPendingBlasBuildQueue {
        public PendingBuildQueue() {
            super();
        }

        public PendingBuildQueue(int maxSections, long maxBytes) {
            super(maxSections, maxBytes);
        }
    }

    /**
     * Fixed-memory, single-write diagnostic for the first authoritative front.
     * Events stay in RAM while scheduling is timing-sensitive and are emitted
     * as one log record only after every required section is bound.
     */
    private static final class FirstFrontBlasFlightRecorder {
        private static final int CAPACITY = 4096;

        private final boolean enabled = Boolean.getBoolean("mcvulkanrt.takeoverFlightRecorder.enabled");
        private final Entry[] entries = enabled ? entries() : new Entry[0];
        private long nextSequence;
        private int nextSlot;
        private boolean dumped;

        private void reset() {
            if (!enabled) {
                return;
            }
            nextSequence = 0L;
            nextSlot = 0;
            dumped = false;
            for (Entry entry : entries) {
                entry.clear();
            }
        }

        private void record(
                String edge,
                SectionKey key,
                long buildSequence,
                long desiredRevision,
                long activeRevision,
                int sourceFlags,
                boolean activeExists,
                boolean baseMatches,
                boolean invalidated
        ) {
            if (!enabled || dumped) {
                return;
            }
            Entry entry = nextEntry();
            entry.setSection(
                    nextSequence,
                    RtTakeoverTimeline.elapsedMillis(),
                    edge,
                    key,
                    buildSequence,
                    desiredRevision,
                    activeRevision,
                    sourceFlags,
                    activeExists,
                    baseMatches,
                    invalidated
            );
        }

        private void recordProgress(
                long viewRevision,
                int required,
                int source,
                int queued,
                int recording,
                int gpu,
                int active,
                int bound
        ) {
            if (!enabled || dumped) {
                return;
            }
            Entry entry = nextEntry();
            entry.setProgress(
                    nextSequence,
                    RtTakeoverTimeline.elapsedMillis(),
                    viewRevision,
                    required,
                    source,
                    queued,
                    recording,
                    gpu,
                    active,
                    bound
            );
        }

        private Entry nextEntry() {
            nextSequence++;
            Entry entry = entries[nextSlot];
            nextSlot = (nextSlot + 1) % entries.length;
            return entry;
        }

        private void dumpOnce(Set<SectionKey> foregroundKeys) {
            if (!enabled || dumped) {
                return;
            }
            dumped = true;
            long firstSequence = Math.max(1L, nextSequence - entries.length + 1L);
            StringBuilder trace = new StringBuilder(16_384);
            int retained = 0;
            for (long sequence = firstSequence; sequence <= nextSequence; sequence++) {
                Entry entry = entries[(int) ((sequence - 1L) % entries.length)];
                if (entry.sequence != sequence
                        || (entry.key != null && !foregroundKeys.contains(entry.key))) {
                    continue;
                }
                if (retained++ > 0) {
                    trace.append(';');
                }
                entry.appendTo(trace);
            }
            MCVulkanRT.LOGGER.info(
                    "rt first-front BLAS flight recorder: events={}, retained={}, overwritten={}, trace={}",
                    nextSequence,
                    retained,
                    Math.max(0L, nextSequence - entries.length),
                    trace
            );
        }

        private static Entry[] entries() {
            Entry[] result = new Entry[CAPACITY];
            for (int index = 0; index < result.length; index++) {
                result[index] = new Entry();
            }
            return result;
        }

        private static final class Entry {
            private long sequence;
            private long elapsedMillis;
            private String edge;
            private SectionKey key;
            private long buildSequence;
            private long desiredRevision;
            private long activeRevision;
            private int sourceFlags;
            private boolean activeExists;
            private boolean baseMatches;
            private boolean invalidated;
            private long viewRevision;
            private int required;
            private int source;
            private int queued;
            private int recording;
            private int gpu;
            private int active;
            private int bound;

            private void setSection(
                    long sequence,
                    long elapsedMillis,
                    String edge,
                    SectionKey key,
                    long buildSequence,
                    long desiredRevision,
                    long activeRevision,
                    int sourceFlags,
                    boolean activeExists,
                    boolean baseMatches,
                    boolean invalidated
            ) {
                clear();
                this.sequence = sequence;
                this.elapsedMillis = elapsedMillis;
                this.edge = Objects.requireNonNull(edge, "edge");
                this.key = Objects.requireNonNull(key, "key");
                this.buildSequence = buildSequence;
                this.desiredRevision = desiredRevision;
                this.activeRevision = activeRevision;
                this.sourceFlags = sourceFlags;
                this.activeExists = activeExists;
                this.baseMatches = baseMatches;
                this.invalidated = invalidated;
            }

            private void setProgress(
                    long sequence,
                    long elapsedMillis,
                    long viewRevision,
                    int required,
                    int source,
                    int queued,
                    int recording,
                    int gpu,
                    int active,
                    int bound
            ) {
                clear();
                this.sequence = sequence;
                this.elapsedMillis = elapsedMillis;
                this.edge = "progress";
                this.viewRevision = viewRevision;
                this.required = required;
                this.source = source;
                this.queued = queued;
                this.recording = recording;
                this.gpu = gpu;
                this.active = active;
                this.bound = bound;
            }

            private void appendTo(StringBuilder output) {
                output.append('{').append(sequence).append('@').append(elapsedMillis).append("ms:").append(edge);
                if (key == null) {
                    output.append(",view=").append(viewRevision)
                            .append(",required=").append(required)
                            .append(",source=").append(source)
                            .append(",queued=").append(queued)
                            .append(",recording=").append(recording)
                            .append(",gpu=").append(gpu)
                            .append(",active=").append(active)
                            .append(",bound=").append(bound);
                } else {
                    output.append(",key=").append(key)
                            .append(",build=").append(buildSequence)
                            .append(",desired=").append(desiredRevision)
                            .append(",activeRevision=").append(activeRevision)
                            .append(",flags=0x").append(Integer.toHexString(sourceFlags))
                            .append(",activeExists=").append(activeExists)
                            .append(",baseMatches=").append(baseMatches)
                            .append(",invalidated=").append(invalidated);
                }
                output.append('}');
            }

            private void clear() {
                sequence = 0L;
                elapsedMillis = 0L;
                edge = null;
                key = null;
                buildSequence = -1L;
                desiredRevision = -1L;
                activeRevision = -1L;
                sourceFlags = 0;
                activeExists = false;
                baseMatches = false;
                invalidated = false;
                viewRevision = -1L;
                required = 0;
                source = 0;
                queued = 0;
                recording = 0;
                gpu = 0;
                active = 0;
                bound = 0;
            }
        }
    }

    public static final class PendingBuildOwnership {
        private final Map<SectionKey, SectionTriangleMesh> asyncOwners = new HashMap<>();

        public boolean enqueueIfUnowned(SectionTriangleMesh mesh, PendingBuildQueue queue) {
            return enqueueIfUnowned(mesh, (RtPendingBlasBuildQueue) queue);
        }

        boolean enqueueIfUnowned(SectionTriangleMesh mesh, RtPendingBlasBuildQueue queue) {
            Objects.requireNonNull(mesh, "mesh");
            Objects.requireNonNull(queue, "queue");
            if (queue.owns(mesh) || asyncOwners.get(mesh.key()) == mesh) {
                return false;
            }
            queue.enqueue(mesh);
            return true;
        }

        public boolean ownsSection(SectionKey key, PendingBuildQueue queue) {
            return ownsSection(key, (RtPendingBlasBuildQueue) queue);
        }

        boolean ownsSection(SectionKey key, RtPendingBlasBuildQueue queue) {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(queue, "queue");
            return queue.contains(key) || asyncOwners.containsKey(key);
        }

        public List<SectionTriangleMesh> claimAsync(List<SectionTriangleMesh> meshes) {
            Objects.requireNonNull(meshes, "meshes");
            LinkedHashMap<SectionKey, SectionTriangleMesh> claimed = new LinkedHashMap<>();
            for (SectionTriangleMesh mesh : meshes) {
                Objects.requireNonNull(mesh, "mesh");
                SectionTriangleMesh duplicate = claimed.putIfAbsent(mesh.key(), mesh);
                if (duplicate != null && duplicate != mesh) {
                    throw new IllegalArgumentException("async BLAS batch contains multiple source generations: " + mesh.key());
                }
            }
            List<SectionTriangleMesh> accepted = new ArrayList<>(claimed.size());
            for (SectionTriangleMesh mesh : claimed.values()) {
                SectionTriangleMesh currentOwner = asyncOwners.get(mesh.key());
                if (currentOwner == mesh) {
                    continue;
                }
                /*
                 * A real Minecraft content update may arrive while the previous
                 * generation is still recording or executing on the build queue.
                 * The old submission remains alive until its fence retires, but
                 * logical ownership must move to the newest immutable source
                 * mesh. Late completion uses identity-conditional release and
                 * cannot erase this replacement owner.
                 */
                asyncOwners.put(mesh.key(), mesh);
                accepted.add(mesh);
            }
            return List.copyOf(accepted);
        }

        public void invalidateAsync(SectionKey key) {
            asyncOwners.remove(Objects.requireNonNull(key, "key"));
        }

        public void releaseAsync(SectionTriangleMesh mesh) {
            Objects.requireNonNull(mesh, "mesh");
            asyncOwners.remove(mesh.key(), mesh);
        }

        public void releaseAsync(Collection<SectionTriangleMesh> meshes) {
            Objects.requireNonNull(meshes, "meshes");
            for (SectionTriangleMesh mesh : meshes) {
                releaseAsync(mesh);
            }
        }

        public void clearAsync() {
            asyncOwners.clear();
        }
    }

    public record TlasBuildInput(
            long revision,
            long resourceRevision,
            long materialRevision,
            RendererViewState viewState,
            List<SectionKey> sectionKeys,
            Map<SectionKey, Long> sectionContentRevisions,
            List<RtAccelerationStructure.TlasInstance> instances,
            RtSceneMaterialTable.Snapshot materialSnapshot,
            int pendingSectionBuilds,
            long pendingTriangles,
            long cachedTriangles,
            int baseInstances,
            int farFieldInstances,
            int uncoveredSections
    ) {
        public TlasBuildInput(
                long revision,
                long resourceRevision,
                List<SectionKey> sectionKeys,
                List<RtAccelerationStructure.TlasInstance> instances,
                RtSceneMaterialTable.Snapshot materialSnapshot,
                int pendingSectionBuilds,
                long pendingTriangles,
                long cachedTriangles,
                int baseInstances,
                int farFieldInstances,
                int uncoveredSections
        ) {
            this(
                    revision,
                    resourceRevision,
                    materialSnapshot.revision(),
                    RendererViewState.allResident(),
                    sectionKeys,
                    zeroRevisions(sectionKeys),
                    instances,
                    materialSnapshot,
                    pendingSectionBuilds,
                    pendingTriangles,
                    cachedTriangles,
                    baseInstances,
                    farFieldInstances,
                    uncoveredSections
            );
        }

        public TlasBuildInput(
                long revision,
                long resourceRevision,
                List<SectionKey> sectionKeys,
                List<RtAccelerationStructure.TlasInstance> instances,
                RtSceneMaterialTable.Snapshot materialSnapshot,
                int pendingSectionBuilds,
                long pendingTriangles,
                long cachedTriangles
        ) {
            this(
                    revision,
                    resourceRevision,
                    materialSnapshot.revision(),
                    RendererViewState.allResident(),
                    sectionKeys,
                    zeroRevisions(sectionKeys),
                    instances,
                    materialSnapshot,
                    pendingSectionBuilds,
                    pendingTriangles,
                    cachedTriangles,
                    Objects.requireNonNull(instances, "instances").size(),
                    0,
                    0
            );
        }

        public TlasBuildInput {
            viewState = Objects.requireNonNull(viewState, "viewState");
            sectionKeys = RendererViewState.canonicalSectionKeys(sectionKeys);
            sectionContentRevisions = Map.copyOf(Objects.requireNonNull(
                    sectionContentRevisions,
                    "sectionContentRevisions"
            ));
            instances = List.copyOf(instances);
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            if (revision < 0L || resourceRevision < 0L || materialRevision < 0L) {
                throw new IllegalArgumentException("scene and resource revisions must not be negative");
            }
            if (!RendererViewState.isCanonicalSectionKeyList(sectionKeys)) {
                throw new IllegalArgumentException("section coverage keys must be canonical and duplicate-free");
            }
            if (sectionContentRevisions.size() != sectionKeys.size()) {
                throw new IllegalArgumentException("section content revision count must match section keys");
            }
            for (SectionKey sectionKey : sectionKeys) {
                if (!sectionContentRevisions.containsKey(sectionKey)) {
                    throw new IllegalArgumentException("section content revisions must exactly cover section keys");
                }
            }
            if (!instances.isEmpty() && materialSnapshot.sectionCount() == 0) {
                throw new IllegalArgumentException("TLAS instances require at least one material slot");
            }
            for (RtAccelerationStructure.TlasInstance instance : instances) {
                if (instance.customIndex() >= materialSnapshot.sectionCount()) {
                    throw new IllegalArgumentException("TLAS instance custom index exceeds material slot count");
                }
            }
            if (pendingSectionBuilds < 0) {
                throw new IllegalArgumentException("pendingSectionBuilds must not be negative");
            }
            if (pendingTriangles < 0L) {
                throw new IllegalArgumentException("pendingTriangles must not be negative");
            }
            if (cachedTriangles < 0L) {
                throw new IllegalArgumentException("cachedTriangles must not be negative");
            }
            if (baseInstances < 0 || farFieldInstances < 0 || uncoveredSections < 0) {
                throw new IllegalArgumentException("Base/FarField coverage counts must not be negative");
            }
            if ((long) baseInstances + farFieldInstances != instances.size()) {
                throw new IllegalArgumentException("Base/FarField instance counts must cover the TLAS instances");
            }
        }

        public boolean hasPendingSectionBuilds() {
            return pendingSectionBuilds > 0;
        }

        private static Map<SectionKey, Long> zeroRevisions(List<SectionKey> keys) {
            Map<SectionKey, Long> revisions = new LinkedHashMap<>();
            for (SectionKey key : keys) {
                revisions.put(key, 0L);
            }
            return revisions;
        }
    }

    public record TlasBuildStats(
            long revision,
            long resourceRevision,
            long materialRevision,
            int instances,
            int pendingSectionBuilds,
            long pendingTriangles,
            long cachedTriangles
    ) {
        public TlasBuildStats {
            if (revision < 0L || resourceRevision < 0L || materialRevision < 0L) {
                throw new IllegalArgumentException("section revisions must not be negative");
            }
            if (instances < 0) {
                throw new IllegalArgumentException("instances must not be negative");
            }
            if (pendingSectionBuilds < 0) {
                throw new IllegalArgumentException("pendingSectionBuilds must not be negative");
            }
            if (pendingTriangles < 0L) {
                throw new IllegalArgumentException("pendingTriangles must not be negative");
            }
            if (cachedTriangles < 0L) {
                throw new IllegalArgumentException("cachedTriangles must not be negative");
            }
        }

        public boolean hasPendingSectionBuilds() {
            return pendingSectionBuilds > 0;
        }
    }

    private record ActiveViewSnapshot(
            List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries,
            List<RtFarFieldBlasCache.ActiveCell> farFieldCells,
            List<RtSectionInstanceAdmission.FarFieldCell> admittedFarFieldCells,
            List<SectionKey> coveredSectionKeys,
            List<RtAccelerationStructure.TlasInstance> instances,
            int instanceLayoutHash,
            int uncoveredSections
    ) {
        private ActiveViewSnapshot {
            baseEntries = List.copyOf(baseEntries);
            farFieldCells = List.copyOf(farFieldCells);
            admittedFarFieldCells = List.copyOf(admittedFarFieldCells);
            coveredSectionKeys = List.copyOf(coveredSectionKeys);
            instances = List.copyOf(instances);
            if (!RendererViewState.isCanonicalSectionKeyList(coveredSectionKeys)) {
                throw new IllegalArgumentException("active Base/FarField coverage must be canonical and duplicate-free");
            }
            int instanceCount = baseEntries.size() + farFieldCells.size();
            if (instances.size() != instanceCount) {
                throw new IllegalArgumentException("active TLAS instance count must match Base/FarField entries");
            }
            if (uncoveredSections < 0) {
                throw new IllegalArgumentException("active view uncovered section count must not be negative");
            }
        }

        private ActiveViewSnapshot withTlasInstances(ActiveViewTlasInstances tlasInstances) {
            return new ActiveViewSnapshot(
                    baseEntries,
                    farFieldCells,
                    admittedFarFieldCells,
                    coveredSectionKeys,
                    tlasInstances.instances(),
                    tlasInstances.instanceLayoutHash(),
                    uncoveredSections
            );
        }

        private static ActiveViewSnapshot empty() {
            return new ActiveViewSnapshot(List.of(), List.of(), List.of(), List.of(), List.of(), 0, 0);
        }
    }

    private record ActiveViewTlasInstances(
            List<RtAccelerationStructure.TlasInstance> instances,
            int instanceLayoutHash
    ) {
        private ActiveViewTlasInstances {
            instances = List.copyOf(instances);
        }
    }

    public enum ActiveViewRefresh {
        HIT,
        MATERIAL_ONLY,
        TOPOLOGY
    }

    private record ActiveInstanceIdentity(Object key, long blasDeviceAddress, int materialSlot) {
        private ActiveInstanceIdentity {
            key = Objects.requireNonNull(key, "key");
            if (blasDeviceAddress == 0L) {
                throw new IllegalArgumentException("active instance BLAS address must not be null");
            }
            if (materialSlot < 0) {
                throw new IllegalArgumentException("active instance material slot must not be negative");
            }
        }
    }

    private record RetiredSectionBlas(SectionKey key, long safeAfterRevision, RtAccelerationStructure accelerationStructure) {
        private RetiredSectionBlas {
            key = Objects.requireNonNull(key, "key");
            if (safeAfterRevision < 0L) {
                throw new IllegalArgumentException("safeAfterRevision must not be negative");
            }
            accelerationStructure = Objects.requireNonNull(accelerationStructure, "accelerationStructure");
        }
    }

}
