package top.ceroxe.mcvulkanrt.renderer.rt.acceleration;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;
import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.RendererRtDiagnostics;
import top.ceroxe.mcvulkanrt.renderer.RendererForegroundWork;
import top.ceroxe.mcvulkanrt.renderer.RtCausalitySink;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameCausality;
import top.ceroxe.mcvulkanrt.renderer.SectionCausalitySnapshot;
import top.ceroxe.mcvulkanrt.renderer.SectionRevisionSnapshot;
import top.ceroxe.mcvulkanrt.renderer.rt.device.RtCommandContext;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtMaterialState;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtSceneMaterialTable;
import top.ceroxe.mcvulkanrt.renderer.SectionLifecycleFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.rt.material.RtTextureCatalog;

import java.util.ArrayList;
import java.util.ArrayDeque;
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
    private static final int FOREGROUND_SUBMISSION_MAX_SECTIONS = 16;
    private static final long FOREGROUND_SUBMISSION_MAX_TRIANGLES = 384_000L;
    private static final int FOREGROUND_RECOVERY_MAX_INSPECTIONS_PER_FRAME = 128;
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
    private final MaterialReuseCache materialReuseCache = new MaterialReuseCache();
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
    private final Map<SectionKey, RendererFrameCausality> desiredSectionCausalities = new HashMap<>();
    private final Map<SectionKey, RendererFrameCausality> activeSectionCausalities = new HashMap<>();
    /** Diagnostic-only provenance for the newest requested source generation. */
    private final Map<SectionKey, Integer> desiredSectionSourceFlags = new HashMap<>();
    private final Map<SectionKey, Long> sectionMaterialGenerations = new HashMap<>();
    private final RtMaterialState<SectionKey> materialState;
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
    /**
     * Durable successor work ledger. Authority is a demand publication; this
     * set is the transaction-owned list of required sections that still lack a
     * current active BLAS. Keeping the two identities separate lets an evicted
     * foreground queue entry be re-admitted on the next budget pass.
     */
    private final Set<SectionKey> requiredForegroundWork = new LinkedHashSet<>();
    /**
     * Persistent fair cursor for required work that temporarily lost queue/async ownership.
     * Membership remains authoritative in {@link #requiredForegroundWork}; this deque only owns
     * bounded recovery order, so a 4096-section successor cannot refill and evict a 512-slot queue
     * before the first Vulkan submission gets a chance to run.
     */
    private final ArrayDeque<SectionKey> requiredForegroundRecoveryQueue = new ArrayDeque<>();
    private RendererForegroundWork foregroundWork = RendererForegroundWork.untraced(
            RendererViewState.allResident(),
            Set.of()
    );
    private PackedSectionMembership authoritativeForegroundSectionKeys = PackedSectionMembership.empty();
    private PackedSectionMembership sourceSectionMembership = PackedSectionMembership.empty();
    private PackedSectionMembership residentSectionMembership = PackedSectionMembership.empty();
    private PackedSectionMembership activeSectionMembership = PackedSectionMembership.empty();
    private PackedSectionMembership recordingSectionMembership = PackedSectionMembership.empty();
    private PackedSectionMembership gpuInFlightSectionMembership = PackedSectionMembership.empty();
    private PackedSectionMembership boundSectionMembership = PackedSectionMembership.empty();
    private final PackedSectionMembership.Builder sourceSectionMembershipBuilder =
            PackedSectionMembership.builder(0);
    private final PackedSectionMembership.Builder residentSectionMembershipBuilder =
            PackedSectionMembership.builder(0);
    private final PackedSectionMembership.Builder recordingSectionMembershipBuilder =
            PackedSectionMembership.builder(0);
    private final PackedSectionMembership.Builder gpuInFlightSectionMembershipBuilder =
            PackedSectionMembership.builder(0);
    private final PackedSectionMembership.Builder boundSectionMembershipBuilder =
            PackedSectionMembership.builder(0);
    private final PackedSectionMembership.Builder activeCoverageMembershipBuilder =
            PackedSectionMembership.builder(0);
    private long publishedSourceSectionMembershipRevision = -1L;
    private long publishedResidentSectionMembershipRevision = -1L;
    /* The shared empty publication is the descriptor-visible generation zero. */
    private long publishedActiveSectionMembershipRevision;
    private long publishedRecordingSectionMembershipRevision = -1L;
    private long publishedGpuInFlightSectionMembershipRevision = -1L;
    private long publishedBoundSectionMembershipRevision = Long.MIN_VALUE;
    private Set<SectionKey> buildPrioritySectionKeys = Set.of();
    private long sourceMeshMembershipRevision;
    private long recordingMembershipRevision;
    private long gpuInFlightMembershipRevision;
    private long authoritativeForegroundMembershipRevision;
    private ActiveViewSnapshot cachedActiveView = ActiveViewSnapshot.empty();
    private ActiveInstanceIdentity[] activeInstanceIdentities = new ActiveInstanceIdentity[0];
    private final Map<Object, ActiveInstanceIdentity> activeIdentityCache = new HashMap<>();
    private final Map<SectionKey, Map.Entry<SectionKey, RtAccelerationStructure>> activeBaseEntryCache =
            new HashMap<>();
    /*
     * Material slots are already the canonical TLAS custom-index order. A
     * camera turn changes admission frequently, but it does not reshuffle
     * those persistent slots. Reusing this sparse slot table turns active-view
     * ordering into O(n + slotCount) placement instead of comparator-driven
     * O(n log n) HashMap lookups on the render thread.
     */
    @SuppressWarnings("unchecked")
    private Map.Entry<SectionKey, RtAccelerationStructure>[] activeBaseEntriesByMaterialSlot =
            (Map.Entry<SectionKey, RtAccelerationStructure>[]) new Map.Entry<?, ?>[0];
    private int[] activeBaseTouchedSlots = new int[0];
    private int activeBaseTouchedSlotCount;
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
    private SectionRevisionSnapshot cachedActiveSectionContentRevisions = SectionRevisionSnapshot.empty();
    private ActiveViewSnapshot cachedContentRevisionView = ActiveViewSnapshot.empty();
    private long cachedContentRevisionSceneRevision = -1L;
    private long cachedContentRevisionGeometryRevision = -1L;
    private long cachedActiveViewGeometryRevision = -1L;
    private long cachedActiveViewMaterialRevision = -1L;
    private long cachedActiveViewResidentMembershipRevision = -1L;
    private long cachedActiveViewCompletedBlasMembershipRevision = -1L;
    private long cachedActiveViewSourceGeometryRevision = -1L;
    private long cachedActiveViewSourceMaterialRevision = -1L;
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
    private long sourceGeometryPublicationRevision;
    private long sourceMaterialPublicationRevision;
    /** Changes only when a section gains or loses renderer-owned residency. */
    private long residentSectionMembershipRevision;
    /** Changes only when a source key gains or loses its completed exact BLAS. */
    private long completedBlasMembershipRevision;
    private long lastFirstFrontProgressSignature = Long.MIN_VALUE;
    private boolean lastFirstFrontProgressComplete;
    private long nextFirstFrontProgressLogNanos;
    private final StageCoverageProof firstFrontSourceCoverage = new StageCoverageProof();
    private final StageCoverageProof firstFrontQueuedCoverage = new StageCoverageProof();
    private final StageCoverageProof firstFrontRecordingCoverage = new StageCoverageProof();
    private final StageCoverageProof firstFrontGpuCoverage = new StageCoverageProof();
    private final StageCoverageProof firstFrontActiveCoverage = new StageCoverageProof();
    private final StageCoverageProof firstFrontBoundCoverage = new StageCoverageProof();
    private final StageCoverageProof activeViewForegroundCoverage = new StageCoverageProof();
    private final RendererRtDiagnostics diagnostics;
    private boolean closed;

    public RtSectionBlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes
    ) {
        this(device, allocator, commandContext, scratchAlignmentBytes, RendererRtDiagnostics.noop());
    }

    public RtSectionBlasCache(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes,
            RendererRtDiagnostics diagnostics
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
                positiveLongProperty(MAX_CACHED_BYTES_PROPERTY, SceneCacheBudget.DEFAULT.maxRtCachedBlasBytes()),
                diagnostics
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
                maxCachedBytes,
                RendererRtDiagnostics.noop()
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
        this(
                device,
                allocator,
                commandContext,
                scratchAlignmentBytes,
                maxBuildsPerFrame,
                maxTrianglesPerFrame,
                maxAsyncBuildsInFlight,
                maxAsyncBuildSectionsInFlight,
                maxAsyncBuildBytesInFlight,
                maxPendingSections,
                maxPendingBytes,
                maxCachedSections,
                maxCachedBytes,
                RendererRtDiagnostics.noop()
        );
    }

    private RtSectionBlasCache(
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
            long maxCachedBytes,
            RendererRtDiagnostics diagnostics
    ) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
        this.commandContext = Objects.requireNonNull(commandContext, "commandContext");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.materialState = new RtMaterialState<>(diagnostics.materials());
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
                false,
                false,
                false
        );
        this.activeInstanceAdmission = new RtSectionInstanceAdmission(
                maxViewInstances,
                maxFarFieldInstances,
                viewInstanceRetentionMargin,
                false,
                false,
                false
        );
        this.farFieldBlasCache = new RtFarFieldBlasCache(
                device,
                allocator,
                commandContext,
                scratchAlignmentBytes,
                diagnostics.materials()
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
        enqueue(
                builtMeshes,
                contentRevisions,
                sourceFlags,
                removedSectionKeys,
                fullResyncRequested,
                RendererFrameCausality.untraced(0L)
        );
    }

    public synchronized void enqueue(
            Map<SectionKey, SectionTriangleMesh> builtMeshes,
            Map<SectionKey, Long> contentRevisions,
            Map<SectionKey, Integer> sourceFlags,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested,
            RendererFrameCausality causality
    ) {
        Objects.requireNonNull(causality, "causality");
        boolean profileEnqueue = diagnostics.edges().enabled();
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
            if (hadCompletedBlases) {
                publishActiveSectionMembershipCleared();
            }
            activeBaseEntryCache.clear();
            clearActiveBaseSlotTable();
            sectionTriangleCounts.clear();
            sectionBlasStorageBytes.clear();
            sectionMaterials.clear();
            sourceMeshMaterials.clear();
            materialReuseCache.clear();
            boolean hadSourceMeshes = !sectionSourceMeshes.isEmpty();
            sectionSourceMeshes.clear();
            if (hadSourceMeshes) {
                publishSourceSectionMembershipChange();
            }
            deferredEmptySectionRemovals.clear();
            interactiveBuildPrioritySectionKeys.clear();
            residentSectionKeys.clear();
            sectionGeometryGenerations.clear();
            desiredSectionContentRevisions.clear();
            activeSectionContentRevisions.clear();
            desiredSectionCausalities.clear();
            activeSectionCausalities.clear();
            desiredSectionSourceFlags.clear();
            requiredForegroundWork.clear();
            requiredForegroundRecoveryQueue.clear();
            firstFrontFlightRecorder.reset();
            sectionMaterialGenerations.clear();
            clearMaterialSlots();
            cachedTriangles = 0L;
            cachedBlasBytes = 0L;
            cachedSourceMeshBytes = 0L;
            if (hadResidentSections) {
                residentSectionMembershipRevision = Math.incrementExact(residentSectionMembershipRevision);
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
            desiredSectionCausalities.put(mesh.key(), causality);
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
            diagnostics.causality().firstFrontSection(
                    "blasCpuGeneration",
                    mesh.key(),
                    desiredSectionContentRevisions.getOrDefault(mesh.key(), 0L),
                    "triangles=" + mesh.triangleCount()
            );
            diagnostics.causality().section(
                    RtCausalitySink.Stage.BLAS_GENERATION,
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

        reconcileRequiredForegroundWork();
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
        acceptForegroundWork(RendererForegroundWork.untraced(
                nextViewState,
                nextRetainedPresentationSectionKeys
        ));
    }

    public synchronized void acceptForegroundWork(RendererForegroundWork nextForegroundWork) {
        Objects.requireNonNull(nextForegroundWork, "nextForegroundWork");
        RendererViewState nextViewState = nextForegroundWork.viewState();
        Set<SectionKey> immutableRetainedPresentationSectionKeys =
                nextForegroundWork.retainedPresentationSectionKeys();
        if (foregroundWork.equals(nextForegroundWork)
                && retainedPresentationSectionKeys.equals(immutableRetainedPresentationSectionKeys)) {
            return;
        }
        boolean retainedPresentationChanged = !retainedPresentationSectionKeys.equals(
                immutableRetainedPresentationSectionKeys
        );
        boolean admissionInputsChanged = !sameAdmissionInputs(viewState, nextViewState);
        viewState = nextViewState;
        foregroundWork = nextForegroundWork;
        retainedPresentationSectionKeys = immutableRetainedPresentationSectionKeys;
        releaseUnretainedEmptySections();
        if (!admissionInputsChanged && !retainedPresentationChanged) {
            return;
        }
        PackedSectionMembership nextAuthoritativeForegroundSectionKeys = nextForegroundWork.sectionKeys();
        if (!authoritativeForegroundSectionKeys.equals(nextAuthoritativeForegroundSectionKeys)) {
            authoritativeForegroundMembershipRevision = Math.incrementExact(
                    authoritativeForegroundMembershipRevision
            );
        }
        authoritativeForegroundSectionKeys = nextAuthoritativeForegroundSectionKeys;
        reconcileRequiredForegroundWork();
        reconcileActiveSlotsForAuthoritativeForeground();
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
        if (nextViewState.authoritative() && !sectionSourceMeshes.isEmpty()) {
            warmupPlanInvocations++;
            RtSectionInstanceAdmission.Admission desiredAdmission = warmupInstanceAdmission.plan(
                    nextViewState,
                    sourceSectionMembership(),
                    sourceSectionMembership(),
                    sourceMeshMembershipRevision,
                    sourceMeshMembershipRevision
            );
            for (SectionKey key : desiredAdmission.baseSections()) {
                if (!sections.containsKey(key)) {
                    SectionTriangleMesh sourceMesh = sectionSourceMeshes.get(key);
                    if (sourceMesh != null) {
                        pendingBuildOwnership.enqueueIfUnowned(
                                sourceMesh,
                                pendingBuilds,
                                interactiveBuildPrioritySectionKeys,
                                buildPrioritySectionKeys
                        );
                    }
                }
            }
        }
    }

    /**
     * Reserves dense active slots for the immutable successor before its missing BLAS work runs.
     *
     * <p>The descriptor-visible front owns its Vulkan resources through the TLAS/descriptor
     * retirement fence; it must not also occupy the successor's bounded active-slot namespace.
     * Waiting until a newly completed BLAS makes the cache exceed capacity creates a circular
     * dependency at a full window: foreground recordings need slots, while every slot remains
     * attributed to the previous front. Release exactly the number of non-successor slots needed
     * by missing successor members, preserving all remaining reusable BLAS entries.</p>
     */
    private void reconcileActiveSlotsForAuthoritativeForeground() {
        if (authoritativeForegroundSectionKeys.isEmpty() || sections.isEmpty()) {
            return;
        }
        int missingForegroundSections = 0;
        for (SectionKey key : authoritativeForegroundSectionKeys) {
            if (!sections.containsKey(key)) {
                missingForegroundSections++;
            }
        }
        int slotsToRelease = activeSlotsToReleaseForSuccessor(
                configuredMaxCachedSections,
                sections.size(),
                missingForegroundSections
        );
        if (slotsToRelease == 0) {
            return;
        }

        Iterator<Map.Entry<SectionKey, RtAccelerationStructure>> iterator = sections.entrySet().iterator();
        while (iterator.hasNext() && slotsToRelease > 0) {
            Map.Entry<SectionKey, RtAccelerationStructure> entry = iterator.next();
            SectionKey key = entry.getKey();
            if (authoritativeForegroundSectionKeys.contains(key)) {
                continue;
            }
            RtAccelerationStructure retired = entry.getValue();
            iterator.remove();
            publishActiveSectionMembershipRemoved(key);
            activeBaseEntryCache.remove(key);
            diagnostics.causality().section(
                    RtCausalitySink.Stage.BLAS_REMOVED,
                    key,
                    activeSectionContentRevisions.getOrDefault(key, -1L),
                    geometryRevision + 1L,
                    retired.storageBytes(),
                    3
            );
            retireSectionBlas(key, geometryRevision + 1L, retired);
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
            activeSectionContentRevisions.remove(key);
            sectionMaterialGenerations.remove(key);
            evictedCachedSections++;
            removedSections++;
            geometryRevision++;
            materialRevision++;
            slotsToRelease--;
        }
        if (slotsToRelease != 0) {
            throw new IllegalStateException(
                    "authoritative foreground cannot reserve active BLAS slots: missing="
                            + missingForegroundSections
                            + ", active=" + sections.size()
                            + ", authority=" + authoritativeForegroundSectionKeys.size()
                            + ", unreleased=" + slotsToRelease
            );
        }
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
        recoverRequiredForegroundWork();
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
                + ", activeViewSections=" + activeView.coveredSections().size()
                + ", activeBaseInstances=" + activeView.baseEntries().size()
                + ", activeFarFieldInstances=" + activeView.farFieldCells().size()
                + ", uncoveredViewSections=" + currentUncoveredForegroundSections(activeView.coveredSections())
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
                + ", requiredForegroundWork=" + requiredForegroundWork.size()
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
                + ", maxCachedBytes=" + maxCachedBytes
                + ", maxCachedSourceMeshBytes=" + maxCachedSourceMeshBytes
                + ", fullResyncClears=" + fullResyncClears
                + ", " + farFieldBlasCache.summary()
                + "}";
    }

    public synchronized NativeTerrainOwnership terrainOwnership(
            PackedSectionMembership boundSectionKeys,
            long boundWorldRevision
    ) {
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        if (boundWorldRevision < -1L) {
            throw new IllegalArgumentException("bound world revision must be -1 or non-negative");
        }
        long queuedMembershipRevision = pendingBuilds.membershipRevision();
        long ownershipGeneration = terrainOwnershipCache.observeGeneration(
                sourceMeshMembershipRevision,
                queuedMembershipRevision,
                recordingMembershipRevision,
                gpuInFlightMembershipRevision,
                completedBlasMembershipRevision,
                boundWorldRevision,
                authoritativeForegroundMembershipRevision
        );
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
        NativeTerrainOwnership snapshot = NativeTerrainOwnership.fromFrozenSets(
                ownershipGeneration,
                terrainOwnershipCache.freezeSource(sourceSectionMembership(), sourceMeshMembershipRevision),
                pendingBuilds.snapshotMembership(),
                recordingSectionMembership(),
                gpuInFlightSectionMembership(),
                terrainOwnershipCache.freezeActive(activeSectionMembership(), completedBlasMembershipRevision),
                terrainOwnershipCache.freezeBound(boundSectionMembership(boundSectionKeys, boundWorldRevision), boundWorldRevision),
                terrainOwnershipCache.freezeAuthority(
                        authoritativeForegroundSectionKeys, authoritativeForegroundMembershipRevision
                )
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

    /**
     * Returns the scalar generation of the native ownership revision vector without freezing any
     * section collections. Transaction admission uses this hot path as a lifetime anchor.
     */
    public synchronized long terrainOwnershipGeneration(long boundWorldRevision) {
        if (boundWorldRevision < -1L) {
            throw new IllegalArgumentException("bound world revision must be -1 or non-negative");
        }
        return terrainOwnershipCache.observeGeneration(
                sourceMeshMembershipRevision,
                pendingBuilds.membershipRevision(),
                recordingMembershipRevision,
                gpuInFlightMembershipRevision,
                completedBlasMembershipRevision,
                boundWorldRevision,
                authoritativeForegroundMembershipRevision
        );
    }

    /**
     * Captures one section's exact cache ownership chain on demand.  The query
     * walks the bounded async lists instead of maintaining a second lifecycle
     * map which could drift from the scheduler's real owner state.
     */
    public synchronized RtSectionDebugState snapshotSectionDebugState(SectionKey key) {
        Objects.requireNonNull(key, "key");
        long desiredRevision = desiredSectionContentRevisions.getOrDefault(key, -1L);
        long activeRevision = activeSectionContentRevisions.getOrDefault(key, -1L);
        boolean queued = pendingBuilds.contains(key);
        boolean recording = false;
        boolean gpuInFlight = false;
        long buildSequence = -1L;
        for (PendingSectionBlasRecording candidate : pendingAsyncRecordings) {
            if (candidate.containsSection(key)) {
                recording = true;
                buildSequence = Math.max(buildSequence, candidate.sequence());
            }
        }
        for (PendingSectionBlasBuild candidate : pendingAsyncBuilds) {
            if (candidate.containsSection(key)) {
                gpuInFlight = true;
                buildSequence = Math.max(buildSequence, candidate.sequence());
            }
        }
        RendererFrameCausality causality = desiredSectionCausalities.get(key);
        if (causality == null) {
            causality = activeSectionCausalities.get(key);
        }
        if (causality == null) {
            return RtSectionDebugState.absent(key);
        }
        return new RtSectionDebugState(
                key,
                desiredRevision,
                activeRevision,
                sectionGeometryGenerations.getOrDefault(key, -1L),
                sectionMaterialGenerations.getOrDefault(key, -1L),
                buildSequence,
                queued,
                recording,
                gpuInFlight,
                sections.containsKey(key),
                causality
        );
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
        int uncoveredSections = currentUncoveredForegroundSections(activeView.coveredSections());
        int pendingBuilds = Math.addExact(pendingBuildCount, uncoveredSections);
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
        /*
         * Active-view construction already proves a live material slot for
         * every base entry, and RtMaterialState owns the immutable upload
         * generation below. Re-scanning the parallel diagnostics map here made
         * every animated-texture revision an O(active sections) HashMap gate.
         */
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
                activeView.coveredSections(),
                sectionContentRevisions(activeView),
                sectionCausalities(activeView),
                instances,
                materialSnapshot,
                pendingBuilds,
                pendingTriangles,
                totalCachedTriangles,
                activeView.baseEntries().size(),
                activeView.farFieldCells().size(),
                uncoveredSections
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

    private SectionRevisionSnapshot sectionContentRevisions(ActiveViewSnapshot activeView) {
        if (sectionContentRevisionSnapshotCurrent(
                cachedContentRevisionView,
                activeView,
                cachedContentRevisionSceneRevision,
                sceneRevision,
                cachedContentRevisionGeometryRevision,
                geometryRevision
        )) {
            return cachedActiveSectionContentRevisions;
        }
        SectionRevisionSnapshot snapshot = SectionRevisionSnapshot.select(
                activeView.coveredSections(),
                activeSectionContentRevisions,
                cachedActiveSectionContentRevisions
        );
        cachedContentRevisionView = activeView;
        cachedContentRevisionSceneRevision = sceneRevision;
        cachedContentRevisionGeometryRevision = geometryRevision;
        cachedActiveSectionContentRevisions = snapshot;
        return snapshot;
    }

    private SectionCausalitySnapshot sectionCausalities(ActiveViewSnapshot activeView) {
        return SectionCausalitySnapshot.select(
                sectionContentRevisions(activeView),
                activeSectionCausalities
        );
    }

    public static boolean sectionContentRevisionSnapshotCurrent(
            Object cachedView,
            Object currentView,
            long cachedSceneRevision,
            long sceneRevision,
            long cachedGeometryRevision,
            long geometryRevision
    ) {
        return cachedView == currentView
                && cachedSceneRevision == sceneRevision
                && cachedGeometryRevision == geometryRevision;
    }

    synchronized long sceneRevision() {
        return sceneRevision;
    }

    private ActiveViewSnapshot activeViewSnapshot() {
        PackedSectionMembership activeSectionKeys = terrainOwnershipCache.freezeActive(
                activeSectionMembership(), completedBlasMembershipRevision
        );
        PackedSectionMembership residentSections = residentSectionMembership();
        boolean admissionRequiresView = activeInstanceAdmission.viewAffectsAdmission(
                viewState,
                residentSections,
                activeSectionKeys
        );
        RendererViewState admissionView = viewState;
        boolean geometryChanged = cachedActiveViewGeometryRevision != geometryRevision;
        boolean materialChanged = cachedActiveViewMaterialRevision != materialRevision
                || cachedActiveViewSourceMaterialRevision != sourceMaterialPublicationRevision;
        boolean admissionInputsChanged = activeViewTopologyInputsChanged(
                cachedActiveViewResidentMembershipRevision,
                residentSectionMembershipRevision,
                cachedActiveViewCompletedBlasMembershipRevision,
                completedBlasMembershipRevision,
                cachedActiveViewSourceGeometryRevision,
                sourceGeometryPublicationRevision
        )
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
            cachedActiveViewSourceMaterialRevision = sourceMaterialPublicationRevision;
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
                residentSections,
                activeSectionKeys,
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

        clearActiveBaseSlotTable();
        ensureActiveBaseSlotCapacity(materialState.slotCount(), admission.baseSections().size());
        for (SectionKey key : admission.baseSections()) {
            RtAccelerationStructure blas = sections.get(key);
            if (blas != null) {
                Integer materialSlot = materialState.slotFor(key);
                if (materialSlot == null) {
                    throw new IllegalStateException("missing RT section material slot for " + key);
                }
                if (activeBaseEntriesByMaterialSlot[materialSlot] != null) {
                    throw new IllegalStateException("multiple active sections share material slot " + materialSlot);
                }
                activeBaseEntriesByMaterialSlot[materialSlot] = cachedActiveBaseEntry(key, blas);
                activeBaseTouchedSlots[activeBaseTouchedSlotCount++] = materialSlot;
            }
        }
        List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries = new ArrayList<>(
                activeBaseTouchedSlotCount
        );
        for (int materialSlot = 0; materialSlot < materialState.slotCount(); materialSlot++) {
            Map.Entry<SectionKey, RtAccelerationStructure> entry =
                    activeBaseEntriesByMaterialSlot[materialSlot];
            if (entry != null) {
                baseEntries.add(entry);
            }
        }
        List<RtFarFieldBlasCache.ActiveCell> farFieldCells = new ArrayList<>(farFieldBlasCache.activeCells());
        farFieldCells.sort(Comparator.comparingInt(RtFarFieldBlasCache.ActiveCell::materialSlot));

        int instanceCount = Math.addExact(baseEntries.size(), farFieldCells.size());
        activeCoverageMembershipBuilder.reset(instanceCount);
        ActiveInstanceIdentity[] nextIdentities = new ActiveInstanceIdentity[instanceCount];
        int identityIndex = 0;
        for (int materialSlot = 0; materialSlot < materialState.slotCount(); materialSlot++) {
            Map.Entry<SectionKey, RtAccelerationStructure> entry =
                    activeBaseEntriesByMaterialSlot[materialSlot];
            if (entry == null) {
                continue;
            }
            nextIdentities[identityIndex++] = cachedActiveInstanceIdentity(
                    entry.getKey(),
                    entry.getValue().deviceAddress(),
                    materialSlot
            );
            activeCoverageMembershipBuilder.addPacked(SectionPos.asLong(
                    entry.getKey().x(), entry.getKey().y(), entry.getKey().z()
            ));
        }
        int farFieldMaterialSlotOffset = materialState.slotCount();
        for (RtFarFieldBlasCache.ActiveCell farFieldCell : farFieldCells) {
            nextIdentities[identityIndex++] = cachedActiveInstanceIdentity(
                    farFieldCell.cell().key(),
                    farFieldCell.blas().deviceAddress(),
                    Math.addExact(farFieldMaterialSlotOffset, farFieldCell.materialSlot())
            );
            for (SectionKey sourceSection : farFieldCell.cell().sourceSections()) {
                activeCoverageMembershipBuilder.addPacked(SectionPos.asLong(
                        sourceSection.x(), sourceSection.y(), sourceSection.z()
                ));
            }
        }
        if (identityIndex != nextIdentities.length) {
            throw new IllegalStateException("active instance identity count must match Base/FarField entries");
        }
        PackedSectionMembership coveredSections = activeCoverageMembershipBuilder.buildCanonical(
                cachedActiveView.coveredSections()
        );
        if (!Arrays.equals(nextIdentities, activeInstanceIdentities)) {
            if (diagnostics.edges().enabled()) {
                activeViewIdentityChanges++;
                activeViewIdentityAdded += differenceCount(nextIdentities, activeInstanceIdentities);
                activeViewIdentityRemoved += differenceCount(activeInstanceIdentities, nextIdentities);
            }
            activeInstanceIdentities = nextIdentities;
            sceneRevision++;
        }
        activeViewCollectSortMicros += (System.nanoTime() - stageStartNanos) / 1_000L;
        stageStartNanos = System.nanoTime();
        int uncoveredSections = currentUncoveredForegroundSections(coveredSections);
        activeViewCoverageMicros += (System.nanoTime() - stageStartNanos) / 1_000L;
        ActiveViewTlasInstances tlasInstances = tlasInstancesForActiveView(
                baseEntries,
                farFieldCells,
                activeInstanceIdentities,
                coveredSections
        );
        cachedActiveView = ActiveViewSnapshot.freeze(
                baseEntries,
                farFieldCells,
                admission.farFieldCells(),
                coveredSections,
                tlasInstances.instances(),
                tlasInstances.instanceLayoutHash(),
                uncoveredSections
        );
        cachedActiveViewGeometryRevision = geometryRevision;
        cachedActiveViewMaterialRevision = materialRevision;
        cachedActiveViewResidentMembershipRevision = residentSectionMembershipRevision;
        cachedActiveViewCompletedBlasMembershipRevision = completedBlasMembershipRevision;
        cachedActiveViewSourceGeometryRevision = sourceGeometryPublicationRevision;
        cachedActiveViewSourceMaterialRevision = sourceMaterialPublicationRevision;
        cachedAdmissionViewState = viewState;
        cachedAdmissionRequiresView = admissionRequiresView;
        maybeLogActiveViewWindow();
        return cachedActiveView;
    }

    private int currentUncoveredForegroundSections(PackedSectionMembership coveredSections) {
        if (!viewState.authoritative() || authoritativeForegroundSectionKeys.isEmpty()) {
            return 0;
        }
        int covered = activeViewForegroundCoverage.matchedCount(
                authoritativeForegroundSectionKeys,
                authoritativeForegroundMembershipRevision,
                coveredSections,
                Long.MIN_VALUE
        );
        return authoritativeForegroundSectionKeys.size() - covered;
    }

    private ActiveViewTlasInstances tlasInstancesForActiveView(
            List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries,
            List<RtFarFieldBlasCache.ActiveCell> farFieldCells,
            ActiveInstanceIdentity[] activeIdentities,
            Collection<SectionKey> coveredSectionKeys
    ) {
        List<RtAccelerationStructure.TlasInstance> instances = new ArrayList<>(
                baseEntries.size() + farFieldCells.size()
        );
        int identityIndex = 0;
        for (Map.Entry<SectionKey, RtAccelerationStructure> entry : baseEntries) {
            ActiveInstanceIdentity identity = activeIdentities[identityIndex++];
            instances.add(cachedSectionTlasInstance(
                    identity,
                    entry.getKey(),
                    entry.getValue().deviceAddress(),
                    identity.materialSlot()
            ));
        }
        int farFieldMaterialSlotOffset = materialState.slotCount();
        for (RtFarFieldBlasCache.ActiveCell farFieldCell : farFieldCells) {
            ActiveInstanceIdentity identity = activeIdentities[identityIndex++];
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
        if (identityIndex != activeIdentities.length) {
            throw new IllegalStateException("active TLAS identity count must match emitted instances");
        }
        if (activeTlasInstanceCache.size() > ACTIVE_TLAS_INSTANCE_CACHE_MAX_ENTRIES
                || activeIdentityCache.size() > ACTIVE_TLAS_INSTANCE_CACHE_MAX_ENTRIES
                || activeBaseEntryCache.size() > ACTIVE_TLAS_INSTANCE_CACHE_MAX_ENTRIES) {
            /*
             * The cache is an allocation throttle, not a lifetime owner. Clear
             * the advisory table rather than retaining a travelled-through
             * world's stale identities indefinitely; the next frame will
             * repopulate only the active immutable instances.
             */
            activeTlasInstanceCache.clear();
            activeIdentityCache.clear();
            activeBaseEntryCache.clear();
            clearActiveBaseSlotTable();
        }
        List<RtAccelerationStructure.TlasInstance> immutableInstances = List.copyOf(instances);
        return ActiveViewTlasInstances.freeze(
                immutableInstances,
                sectionInstanceLayoutHash(immutableInstances, coveredSectionKeys)
        );
    }

    private void clearActiveBaseSlotTable() {
        for (int index = 0; index < activeBaseTouchedSlotCount; index++) {
            activeBaseEntriesByMaterialSlot[activeBaseTouchedSlots[index]] = null;
        }
        activeBaseTouchedSlotCount = 0;
    }

    @SuppressWarnings("unchecked")
    private void ensureActiveBaseSlotCapacity(int materialSlotCount, int admittedSectionCount) {
        if (activeBaseEntriesByMaterialSlot.length < materialSlotCount) {
            activeBaseEntriesByMaterialSlot = Arrays.copyOf(
                    activeBaseEntriesByMaterialSlot,
                    Math.max(materialSlotCount, activeBaseEntriesByMaterialSlot.length << 1)
            );
        }
        if (activeBaseTouchedSlots.length < admittedSectionCount) {
            activeBaseTouchedSlots = Arrays.copyOf(
                    activeBaseTouchedSlots,
                    Math.max(admittedSectionCount, activeBaseTouchedSlots.length << 1)
            );
        }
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

    /** Reuses immutable active-view entries while the same persistent BLAS remains resident. */
    private Map.Entry<SectionKey, RtAccelerationStructure> cachedActiveBaseEntry(
            SectionKey key,
            RtAccelerationStructure blas
    ) {
        Map.Entry<SectionKey, RtAccelerationStructure> cached = activeBaseEntryCache.get(key);
        if (cached != null && cached.getValue() == blas) {
            return cached;
        }
        Map.Entry<SectionKey, RtAccelerationStructure> created = Map.entry(key, blas);
        activeBaseEntryCache.put(key, created);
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
        /*
         * The presented front is a submitted GPU generation, not an additional active-BLAS
         * residency requirement. Its TLAS, material publication, and retired BLAS resources remain
         * protected by resource fences while this cache builds the logical successor in the same
         * fixed slot budget. Unioning both memberships here made a 4096-slot sliding window require
         * 4096 old slots plus every entering successor slot, so the successor could never become
         * complete. Eviction still consults retainedPresentationSectionKeys when choosing a victim,
         * but members absent from the successor may release their active slot immediately.
         */
        return logicalView;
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

    static boolean activeViewTopologyInputsChanged(
            long cachedResidentRevision,
            long residentRevision,
            long cachedCompletedBlasRevision,
            long completedBlasRevision,
            long cachedSourceGeometryRevision,
            long sourceGeometryRevision
    ) {
        return cachedResidentRevision != residentRevision
                || cachedCompletedBlasRevision != completedBlasRevision
                || cachedSourceGeometryRevision != sourceGeometryRevision;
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
        if (!diagnostics.builds().enabled()) {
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
        diagnostics.builds().aggregate(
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
        activeViewLastGeometryChanged = cachedActiveViewGeometryRevision != geometryRevision
                || activeViewTopologyInputsChanged(
                        cachedActiveViewResidentMembershipRevision,
                        residentSectionMembershipRevision,
                        cachedActiveViewCompletedBlasMembershipRevision,
                        completedBlasMembershipRevision,
                        cachedActiveViewSourceGeometryRevision,
                        sourceGeometryPublicationRevision
                );
        activeViewLastMaterialChanged = cachedActiveViewMaterialRevision != materialRevision
                || cachedActiveViewSourceMaterialRevision != sourceMaterialPublicationRevision;
        activeViewLastAdmissionInputsChanged = activeViewLastGeometryChanged
                || (activeViewLastAdmissionRequiresView || cachedAdmissionRequiresView)
                && !sameAdmissionInputs(cachedAdmissionViewState, viewState);
    }

    private static int differenceCount(ActiveInstanceIdentity[] left, ActiveInstanceIdentity[] right) {
        int count = 0;
        int leftIndex = 0;
        int rightIndex = 0;
        while (leftIndex < left.length) {
            ActiveInstanceIdentity leftIdentity = left[leftIndex];
            while (rightIndex < right.length
                    && right[rightIndex].materialSlot() < leftIdentity.materialSlot()) {
                rightIndex++;
            }
            if (rightIndex >= right.length
                    || right[rightIndex].materialSlot() != leftIdentity.materialSlot()
                    || !right[rightIndex].equals(leftIdentity)) {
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
    private final class EnqueueTiming {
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
            diagnostics.builds().aggregate(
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

    private final class FrameBudgetTiming {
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
            if (!diagnostics.builds().enabled()) {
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
            diagnostics.builds().aggregate(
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
            Collection<SectionKey> coveredSectionKeys
    ) {
        if (!viewState.authoritative()) {
            return 0;
        }
        int uncovered = 0;
        for (SectionKey visibleSectionKey : viewState.visibleSectionKeys()) {
            if (!coveredSectionKeys.contains(visibleSectionKey)) {
                uncovered++;
            }
        }
        return uncovered;
    }

    private int sectionInstanceLayoutHash(
            List<RtAccelerationStructure.TlasInstance> instances,
            Collection<SectionKey> coveredSectionKeys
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
        int uncoveredSections = preserveCommittedView
                ? activeView.uncoveredSections()
                : currentUncoveredForegroundSections(activeView.coveredSections());
        int activeInstances = Math.addExact(activeView.baseEntries().size(), activeView.farFieldCells().size());
        return new TlasBuildStats(
                sceneRevision,
                preserveCommittedView ? cachedActiveViewGeometryRevision : geometryRevision,
                preserveCommittedView ? cachedActiveViewMaterialRevision : materialRevision,
                activeInstances,
                Math.addExact(
                        Math.addExact(pendingSectionBuildCount(), farFieldBlasCache.pendingDesiredBuilds()),
                        uncoveredSections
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
            activeBaseEntryCache.clear();
            clearActiveBaseSlotTable();
            sectionTriangleCounts.clear();
            sectionBlasStorageBytes.clear();
            sectionMaterials.clear();
            sourceMeshMaterials.clear();
            materialReuseCache.clear();
            sectionSourceMeshes.clear();
            deferredEmptySectionRemovals.clear();
            interactiveBuildPrioritySectionKeys.clear();
            residentSectionKeys.clear();
            cachedActiveSectionContentRevisions = SectionRevisionSnapshot.empty();
            cachedContentRevisionView = ActiveViewSnapshot.empty();
            cachedContentRevisionSceneRevision = -1L;
            cachedContentRevisionGeometryRevision = -1L;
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
            if (!sections.containsKey(mesh.key())
                    && !pendingBuildOwnership.ownsSection(mesh.key(), pendingBuilds)) {
                pendingBuilds.enqueue(mesh, interactiveBuildPrioritySectionKeys, buildPrioritySectionKeys);
            }
            return;
        }
        invalidatePendingAsyncBuild(mesh.key());
        recordSourceMesh(mesh, false, materialChanged);
        sourceMeshMaterials.put(mesh.key(), material);
        pendingBuilds.enqueue(mesh, interactiveBuildPrioritySectionKeys, buildPrioritySectionKeys);
    }

    private void reconcileRequiredForegroundWork() {
        PackedSectionMembership requiredSections = foregroundWork.sectionKeys();
        if (requiredSections != authoritativeForegroundSectionKeys) {
            throw new IllegalStateException("foreground work identity must match accepted view authority");
        }
        requiredForegroundWork.retainAll(requiredSections);
        requiredForegroundRecoveryQueue.removeIf(key -> !requiredForegroundWork.contains(key));
        for (SectionKey key : requiredSections) {
            long desiredRevision = desiredSectionContentRevisions.getOrDefault(key, -1L);
            long activeRevision = activeSectionContentRevisions.getOrDefault(key, -1L);
            if (!sections.containsKey(key) || activeRevision != desiredRevision) {
                if (requiredForegroundWork.add(key)) {
                    requiredForegroundRecoveryQueue.addLast(key);
                }
            } else {
                requiredForegroundWork.remove(key);
            }
        }
        requiredForegroundRecoveryQueue.removeIf(key -> !requiredForegroundWork.contains(key));
    }

    /**
     * Re-admits source meshes whose queue/async ownership was lost without overflowing the queue.
     *
     * <p>The old repair scan walked every required section before the 500-microsecond frame budget
     * was checked. Because all required keys were foreground, a successor larger than the pending
     * queue repeatedly evicted its own oldest entries; the next frame reconstructed the same churn.
     * This persistent round-robin queue inspects bounded work and admits only into real free slots.
     * Owned or source-missing keys rotate to the tail, while completed keys leave both owners.</p>
     */
    private void recoverRequiredForegroundWork() {
        if (requiredForegroundWork.isEmpty() || requiredForegroundRecoveryQueue.isEmpty()) {
            return;
        }
        int availableQueueSlots = pendingBuilds.availableSectionCapacity();
        if (availableQueueSlots <= 0) {
            return;
        }
        int inspections = Math.min(
                FOREGROUND_RECOVERY_MAX_INSPECTIONS_PER_FRAME,
                requiredForegroundRecoveryQueue.size()
        );
        while (inspections-- > 0 && availableQueueSlots > 0) {
            SectionKey key = requiredForegroundRecoveryQueue.removeFirst();
            if (!requiredForegroundWork.contains(key)) {
                continue;
            }
            long desiredRevision = desiredSectionContentRevisions.getOrDefault(key, -1L);
            long activeRevision = activeSectionContentRevisions.getOrDefault(key, -1L);
            if (sections.containsKey(key) && activeRevision == desiredRevision) {
                requiredForegroundWork.remove(key);
                continue;
            }
            SectionTriangleMesh sourceMesh = sectionSourceMeshes.get(key);
            if (sourceMesh == null || pendingBuildOwnership.ownsSection(key, pendingBuilds)) {
                requiredForegroundRecoveryQueue.addLast(key);
                continue;
            }
            boolean enqueued = pendingBuildOwnership.enqueueIfUnowned(
                    sourceMesh,
                    pendingBuilds,
                    interactiveBuildPrioritySectionKeys,
                    buildPrioritySectionKeys
            );
            requiredForegroundRecoveryQueue.addLast(key);
            if (enqueued) {
                availableQueueSlots--;
            }
        }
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
        RtSceneMaterialTable.SectionMaterial sourceMaterial = materialForMesh(
                mesh,
                sourceMeshMaterials.getOrDefault(mesh.key(), sectionMaterials.get(mesh.key()))
        );
        RtSceneMaterialTable.SectionMaterial material = sourceMaterial.detachedPublication();
        invalidatePendingAsyncBuild(mesh.key());
        pendingBuilds.cancel(mesh.key());
        promoteCompatibleActiveContentRevision(mesh.key());
        if (material.equals(sectionMaterials.get(mesh.key()))) {
            interactiveBuildPrioritySectionKeys.remove(mesh.key());
            return true;
        }
        recordSourceMesh(mesh, false, true);
        sourceMeshMaterials.put(mesh.key(), sourceMaterial);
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
        RendererFrameCausality causality = desiredSectionCausalities.get(key);
        if (causality == null) {
            throw new IllegalStateException("compatible resident section is missing causality: " + key);
        }
        activeSectionCausalities.put(key, causality);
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

    private RtSceneMaterialTable.SectionMaterial materialForMesh(
            SectionTriangleMesh mesh,
            RtSceneMaterialTable.SectionMaterial reusable
    ) {
        RtSceneMaterialTable.SectionMaterial published = mesh.packedMaterialPublication();
        if (published != null) {
            return published;
        }
        if (reusable != null && reusable.matchesMesh(mesh)) {
            return mesh.publishPackedMaterial(reusable);
        }
        return materialReuseCache.materialFor(mesh).material();
    }

    /**
     * Section material records are immutable and independent of section identity. The mesh owns
     * its selected publication while this bounded inter-section table only narrows candidates by
     * fingerprint. {@link RtSceneMaterialTable.SectionMaterial#matchesMesh(SectionTriangleMesh)}
     * remains the authority, so collisions cannot publish the wrong material or retain BLAS state.
     */
    static final class MaterialReuseCache {
        private static final int MAX_ENTRIES = 8_192;
        private static final long MAX_RETAINED_BYTES = 16L * 1024L * 1024L;

        private final Long2ObjectOpenHashMap<List<RtSceneMaterialTable.SectionMaterial>> materials =
                new Long2ObjectOpenHashMap<>();
        private int materialCount;
        private long retainedBytes;

        MaterialReuseResult materialFor(SectionTriangleMesh mesh) {
            Objects.requireNonNull(mesh, "mesh");
            RtSceneMaterialTable.SectionMaterial published = mesh.packedMaterialPublication();
            if (published != null && !published.meshBackedPublication()) {
                return new MaterialReuseResult(
                        published,
                        MaterialReuseOutcome.GENERATION_HIT
                );
            }
            long fingerprint = materialFingerprint(mesh);
            List<RtSceneMaterialTable.SectionMaterial> candidates = materials.get(fingerprint);
            if (candidates != null) {
                for (RtSceneMaterialTable.SectionMaterial candidate : candidates) {
                    if (candidate.matchesMesh(mesh)) {
                        /*
                         * A first miss may have installed a lazy publication in the mesh's
                         * one-shot cell before this bounded cache detached it. Resolve that same
                         * generation through the retained compact candidate instead of allocating
                         * another packed array on every retry.
                         */
                        if (published == null) {
                            mesh.publishPackedMaterial(candidate);
                        }
                        return new MaterialReuseResult(
                                candidate,
                                published == null
                                        ? MaterialReuseOutcome.HIT
                                        : MaterialReuseOutcome.GENERATION_HIT
                        );
                    }
                }
            }

            MaterialReuseOutcome missCause = candidates == null
                    ? materialCount == 0
                    ? MaterialReuseOutcome.EMPTY
                    : MaterialReuseOutcome.FINGERPRINT_MISS
                    : MaterialReuseOutcome.FINGERPRINT_COLLISION;
            RtSceneMaterialTable.SectionMaterial material = RtSceneMaterialTable.SectionMaterial
                    .fromMesh(mesh)
                    .detachedPublication();
            long materialBytes = material.estimatedBytes();
            if (materialCount >= MAX_ENTRIES || retainedBytes + materialBytes > MAX_RETAINED_BYTES) {
                materials.clear();
                materialCount = 0;
                retainedBytes = 0L;
                candidates = null;
                missCause = MaterialReuseOutcome.CAPACITY_EVICTION;
            }
            if (candidates == null) {
                candidates = new ArrayList<>(1);
                materials.put(fingerprint, candidates);
            }
            candidates.add(material);
            materialCount++;
            retainedBytes += materialBytes;
            return new MaterialReuseResult(material, missCause);
        }

        void clear() {
            materials.clear();
            materialCount = 0;
            retainedBytes = 0L;
        }

        private static long materialFingerprint(SectionTriangleMesh mesh) {
            return ((long) RtSceneMaterialTable.SectionMaterial.meshRecordHash(mesh) << Integer.SIZE)
                    ^ Integer.toUnsignedLong(mesh.faceCount());
        }
    }

    enum MaterialReuseOutcome {
        GENERATION_HIT,
        HIT,
        EMPTY,
        FINGERPRINT_MISS,
        FINGERPRINT_COLLISION,
        CAPACITY_EVICTION
    }

    record MaterialReuseResult(
            RtSceneMaterialTable.SectionMaterial material,
            MaterialReuseOutcome outcome
    ) {
        MaterialReuseResult {
            Objects.requireNonNull(material, "material");
            Objects.requireNonNull(outcome, "outcome");
        }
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
                capturedCausalities(claimedMeshes),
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
                                    recording.meshes(),
                                    diagnostics.edges()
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

    private Map<SectionKey, RendererFrameCausality> capturedCausalities(List<SectionTriangleMesh> meshes) {
        Map<SectionKey, RendererFrameCausality> causalities = new LinkedHashMap<>();
        for (SectionTriangleMesh mesh : meshes) {
            causalities.put(
                    mesh.key(),
                    Objects.requireNonNull(
                            desiredSectionCausalities.get(mesh.key()),
                            "desired section causality"
                    )
            );
        }
        return Map.copyOf(causalities);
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
        discardInvalidatedRecordingsBeforeSubmission();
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
                    recording.causalities(),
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

    private void discardInvalidatedRecordingsBeforeSubmission() {
        Iterator<PendingSectionBlasRecording> iterator = pendingAsyncRecordings.iterator();
        boolean membershipChanged = false;
        try {
            while (iterator.hasNext()) {
                PendingSectionBlasRecording recording = iterator.next();
                if (recording.activeSectionCount() != 0) {
                    continue;
                }

                if (recording.cancelIfQueued(asyncBuildSubmissionExecutor)) {
                    iterator.remove();
                    pendingBuildOwnership.releaseAsync(recording.meshes());
                    membershipChanged = true;
                    continue;
                }
                if (!recording.isDone()) {
                    // A running Vulkan recording owns its native resources until the
                    // worker publishes the RecordedSectionBlasBuild. Cancelling its
                    // Future would discard that publication and leak those resources.
                    continue;
                }

                iterator.remove();
                membershipChanged = true;
                try {
                    SubmittedSectionBlasBuild submitted = recording.complete();
                    recordAsyncWorkerCompletion(recording, submitted.submitElapsedNanos());
                    submitted.recorded().close();
                } catch (RuntimeException | Error ex) {
                    recordAsyncWorkerFailure(recording);
                    throw ex;
                } finally {
                    pendingBuildOwnership.releaseAsync(recording.meshes());
                }
            }
        } finally {
            if (membershipChanged) {
                recordingMembershipRevision = Math.incrementExact(recordingMembershipRevision);
            }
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
        int sectionLimit = foregroundSubmission
                ? FOREGROUND_SUBMISSION_MAX_SECTIONS
                : BACKGROUND_SUBMISSION_MAX_SECTIONS;
        long triangleLimit = foregroundSubmission
                ? FOREGROUND_SUBMISSION_MAX_TRIANGLES
                : BACKGROUND_SUBMISSION_MAX_TRIANGLES;
        /*
         * Adaptive limits control aggregate work admitted during a frame; they
         * must not also define the size of one non-preemptible Vulkan recording.
         * A bounded recording page preserves foreground latency while the async
         * window keeps several pages available for throughput, matching the
         * persistent-work/page discipline used by GPUScene/RDG-style pipelines.
         */
        return new AdaptiveBuildBudget.Limits(
                Math.min(frameLimits.maxBuilds(), sectionLimit),
                Math.min(frameLimits.maxTriangles(), triangleLimit)
        );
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
                    pending.material(result.mesh().key()),
                    pending.causality(result.mesh().key())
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
        replaceSectionBlas(mesh, blas, contentRevision, activeMaterial,
                Objects.requireNonNull(desiredSectionCausalities.get(mesh.key()), "section causality"));
    }

    private void replaceSectionBlas(
            SectionTriangleMesh mesh,
            RtAccelerationStructure blas,
            long contentRevision,
            RtSceneMaterialTable.SectionMaterial activeMaterial,
            RendererFrameCausality causality
    ) {
        SectionKey key = mesh.key();
        RtAccelerationStructure previous = sections.get(key);
        Integer previousTriangles = sectionTriangleCounts.get(key);
        Long previousStorageBytes = sectionBlasStorageBytes.get(key);
        if (previous != null) {
            diagnostics.causality().section(
                    RtCausalitySink.Stage.BLAS_REMOVED,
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
            publishActiveSectionMembershipAdded(key);
        }
        activeSectionContentRevisions.put(key, contentRevision);
        activeSectionCausalities.put(key, causality);
        diagnostics.causality().sectionGeneration(
                causality,
                key,
                contentRevision,
                geometryRevision + 1L,
                sectionMaterialGenerations.getOrDefault(key, -1L),
                -1L,
                sectionGeometryGenerations.getOrDefault(key, -1L),
                -1L,
                -1L,
                0
        );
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
        diagnostics.causality().firstFrontSection(
                "blasActiveInstalled",
                key,
                contentRevision,
                "triangles=" + mesh.triangleCount() + ", previousActive=" + (previous != null)
        );
        diagnostics.causality().section(
                RtCausalitySink.Stage.BLAS_ACTIVE,
                key,
                contentRevision,
                geometryRevision + 1L,
                mesh.triangleCount(),
                previous == null ? 0 : 1
        );
        sectionTriangleCounts.put(key, mesh.triangleCount());
        sectionBlasStorageBytes.put(key, blas.storageBytes());
        RtSceneMaterialTable.SectionMaterial material = activeMaterial == null
                ? null
                : activeMaterial.detachedPublication();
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
            publishSourceSectionMembershipChange();
            addResidentSectionKey(mesh.key());
        }
        if (previous != null) {
            cachedSourceMeshBytes -= previous.estimatedBytes();
        }
        cachedSourceMeshBytes = Math.addExact(cachedSourceMeshBytes, mesh.estimatedBytes());
        boolean proxyGeometryChanged = forceProxyGeometryGeneration
                || previous == null
                || !proxyGeometryMatches(previous, mesh);
        if (proxyGeometryChanged) {
            sectionGeometryGenerations.put(mesh.key(), nextSourceGeneration());
            sourceGeometryPublicationRevision = Math.incrementExact(sourceGeometryPublicationRevision);
        } else if (!sectionGeometryGenerations.containsKey(mesh.key())) {
            throw new IllegalStateException("resident section is missing its proxy geometry generation");
        }
        if (materialChanged || previous == null) {
            sectionMaterialGenerations.put(mesh.key(), nextSourceGeneration());
            sourceMaterialPublicationRevision = Math.incrementExact(sourceMaterialPublicationRevision);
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
            publishSourceSectionMembershipChange();
            cachedSourceMeshBytes = Math.max(0L, cachedSourceMeshBytes - removed.estimatedBytes());
            if (!sections.containsKey(key)) {
                removeResidentSectionKey(key);
            }
        }
    }

    private void publishSourceSectionMembershipChange() {
        sourceMeshMembershipRevision = Math.incrementExact(sourceMeshMembershipRevision);
    }

    private void publishActiveSectionMembershipAdded(SectionKey key) {
        Objects.requireNonNull(key, "key");
        PackedSectionMembership next = activeSectionMembership.withAdded(key);
        if (next == activeSectionMembership) {
            throw new IllegalStateException("active BLAS membership already contains installed section: " + key);
        }
        activeSectionMembership = next;
        completedBlasMembershipRevision = Math.incrementExact(completedBlasMembershipRevision);
        publishedActiveSectionMembershipRevision = completedBlasMembershipRevision;
    }

    private void publishActiveSectionMembershipRemoved(SectionKey key) {
        Objects.requireNonNull(key, "key");
        PackedSectionMembership next = activeSectionMembership.without(key);
        if (next == activeSectionMembership) {
            throw new IllegalStateException("active BLAS membership does not contain removed section: " + key);
        }
        activeSectionMembership = next;
        completedBlasMembershipRevision = Math.incrementExact(completedBlasMembershipRevision);
        publishedActiveSectionMembershipRevision = completedBlasMembershipRevision;
    }

    private void publishActiveSectionMembershipCleared() {
        if (activeSectionMembership.isEmpty()) {
            throw new IllegalStateException("active BLAS membership is already empty");
        }
        activeSectionMembership = PackedSectionMembership.empty();
        completedBlasMembershipRevision = Math.incrementExact(completedBlasMembershipRevision);
        publishedActiveSectionMembershipRevision = completedBlasMembershipRevision;
    }

    private PackedSectionMembership sourceSectionMembership() {
        if (publishedSourceSectionMembershipRevision != sourceMeshMembershipRevision) {
            sourceSectionMembershipBuilder.reset(sectionSourceMeshes.size());
            for (SectionKey key : sectionSourceMeshes.keySet()) {
                sourceSectionMembershipBuilder.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
            }
            sourceSectionMembership = sourceSectionMembershipBuilder.buildCanonical(sourceSectionMembership);
            publishedSourceSectionMembershipRevision = sourceMeshMembershipRevision;
        }
        return sourceSectionMembership;
    }

    private PackedSectionMembership residentSectionMembership() {
        if (publishedResidentSectionMembershipRevision != residentSectionMembershipRevision) {
            residentSectionMembershipBuilder.reset(residentSectionKeys.size());
            for (SectionKey key : residentSectionKeys) {
                residentSectionMembershipBuilder.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
            }
            residentSectionMembership = residentSectionMembershipBuilder.buildCanonical(residentSectionMembership);
            publishedResidentSectionMembershipRevision = residentSectionMembershipRevision;
        }
        return residentSectionMembership;
    }

    private PackedSectionMembership activeSectionMembership() {
        if (publishedActiveSectionMembershipRevision != completedBlasMembershipRevision) {
            throw new IllegalStateException("active BLAS membership publication revision diverged from its owner");
        }
        return activeSectionMembership;
    }

    private PackedSectionMembership recordingSectionMembership() {
        if (publishedRecordingSectionMembershipRevision != recordingMembershipRevision) {
            int expectedSections = 0;
            for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
                expectedSections += recording.activeSectionCount();
            }
            recordingSectionMembershipBuilder.reset(expectedSections);
            for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
                recording.addActiveKeysTo(recordingSectionMembershipBuilder);
            }
            recordingSectionMembership = recordingSectionMembershipBuilder.buildCanonical(recordingSectionMembership);
            publishedRecordingSectionMembershipRevision = recordingMembershipRevision;
        }
        return recordingSectionMembership;
    }

    private PackedSectionMembership gpuInFlightSectionMembership() {
        if (publishedGpuInFlightSectionMembershipRevision != gpuInFlightMembershipRevision) {
            int expectedSections = 0;
            for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
                expectedSections += pending.activeSectionCount();
            }
            gpuInFlightSectionMembershipBuilder.reset(expectedSections);
            for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
                pending.addActiveKeysTo(gpuInFlightSectionMembershipBuilder);
            }
            gpuInFlightSectionMembership = gpuInFlightSectionMembershipBuilder.buildCanonical(gpuInFlightSectionMembership);
            publishedGpuInFlightSectionMembershipRevision = gpuInFlightMembershipRevision;
        }
        return gpuInFlightSectionMembership;
    }

    private PackedSectionMembership boundSectionMembership(
            PackedSectionMembership boundSectionKeys,
            long boundWorldRevision
    ) {
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        if (publishedBoundSectionMembershipRevision != boundWorldRevision) {
            boundSectionMembershipBuilder.reset(boundSectionKeys.size());
            for (SectionKey key : boundSectionKeys) {
                boundSectionMembershipBuilder.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
            }
            boundSectionMembership = boundSectionMembershipBuilder.buildCanonical(boundSectionMembership);
            publishedBoundSectionMembershipRevision = boundWorldRevision;
        }
        return boundSectionMembership;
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

    private void logMaterialSnapshot(String stage, RtSceneMaterialTable.Snapshot snapshot) {
        RtSceneMaterialTable.SnapshotSignature signature = snapshot.signature();
        diagnostics.materials().materialSnapshotChanged(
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
            diagnostics.causality().section(
                    RtCausalitySink.Stage.BLAS_REMOVED,
                    key,
                    activeSectionContentRevisions.getOrDefault(key, -1L),
                    geometryRevision + 1L,
                    removed.storageBytes(),
                    0
            );
            retireSectionBlas(key, geometryRevision + 1L, removed);
            sections.remove(key);
            activeBaseEntryCache.remove(key);
            publishActiveSectionMembershipRemoved(key);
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
        removeSourceMesh(key);
        if (!sections.containsKey(key) && !sectionSourceMeshes.containsKey(key)) {
            removeResidentSectionKey(key);
        }
        sectionGeometryGenerations.remove(key);
        desiredSectionContentRevisions.remove(key);
        activeSectionContentRevisions.remove(key);
        desiredSectionCausalities.remove(key);
        activeSectionCausalities.remove(key);
        desiredSectionSourceFlags.remove(key);
        interactiveBuildPrioritySectionKeys.remove(key);
        sectionMaterialGenerations.remove(key);
    }

    private void evictCachedSectionsUntilWithinBudget(SectionKey protectedKey) {
        while (cachedBlasResourcesOverBudget() && sections.size() > 1) {
            SectionKey evictedKey = firstEvictableCachedSection(sections.keySet(), protectedKey);
            if (evictedKey == null) {
                return;
            }
            RtAccelerationStructure evicted = Objects.requireNonNull(
                    sections.remove(evictedKey),
                    "selected section BLAS"
            );
            publishActiveSectionMembershipRemoved(evictedKey);
            activeBaseEntryCache.remove(evictedKey);
            diagnostics.causality().section(
                    RtCausalitySink.Stage.BLAS_REMOVED,
                    evictedKey,
                    activeSectionContentRevisions.getOrDefault(evictedKey, -1L),
                    geometryRevision + 1L,
                    evicted.storageBytes(),
                    2
            );
            retireSectionBlas(evictedKey, geometryRevision + 1L, evicted);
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

    /**
     * Selects an active-cache slot without invalidating either the successor or an in-flight build.
     *
     * <p>The bound front keeps its own immutable TLAS/material publication, while removed BLAS
     * resources enter {@link #retiredSectionBlases} until the protected resource revision passes.
     * Consequently a committed-front member that is absent from the current successor may release
     * its active cache slot immediately; retaining it in both owners would require an overlap budget
     * and let every camera step grow the dense active map beyond its configured limit.</p>
     */
    private SectionKey firstEvictableCachedSection(Iterable<SectionKey> sectionKeys, SectionKey protectedKey) {
        return firstEvictableSection(
                sectionKeys,
                protectedKey,
                retainedPresentationSectionKeys,
                authoritativeForegroundSectionKeys
        );
    }

    public static SectionKey firstEvictableSection(
            Iterable<SectionKey> sectionKeys,
            SectionKey protectedKey,
            Set<SectionKey> retainedPresentationSectionKeys,
            Set<SectionKey> successorSectionKeys
    ) {
        Objects.requireNonNull(sectionKeys, "sectionKeys");
        Objects.requireNonNull(retainedPresentationSectionKeys, "retainedPresentationSectionKeys");
        Objects.requireNonNull(successorSectionKeys, "successorSectionKeys");
        for (SectionKey key : sectionKeys) {
            Objects.requireNonNull(key, "section key");
            if (!key.equals(protectedKey)
                    && !retainedPresentationSectionKeys.contains(key)
                    && !successorSectionKeys.contains(key)) {
                return key;
            }
        }
        for (SectionKey key : sectionKeys) {
            if (!key.equals(protectedKey)
                    && retainedPresentationSectionKeys.contains(key)
                    && !successorSectionKeys.contains(key)) {
                return key;
            }
        }
        return null;
    }

    public static int activeSlotsToReleaseForSuccessor(
            int capacity,
            int activeSections,
            int missingSuccessorSections
    ) {
        if (capacity <= 0 || activeSections < 0 || activeSections > capacity
                || missingSuccessorSections < 0 || missingSuccessorSections > capacity) {
            throw new IllegalArgumentException("invalid active-slot successor accounting");
        }
        return Math.max(0, missingSuccessorSections - (capacity - activeSections));
    }

    private boolean cachedResourcesOverBudget() {
        return cachedBlasResourcesOverBudget() || cachedSourceMeshBytes > maxCachedSourceMeshBytes;
    }

    private boolean cachedBlasResourcesOverBudget() {
        return sections.size() > configuredMaxCachedSections || cachedBlasBytes > maxCachedBytes;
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
        return !authoritativeForegroundSectionKeys.isEmpty()
                && firstFrontActiveCoverage.matchedCount(
                        authoritativeForegroundSectionKeys,
                        authoritativeForegroundMembershipRevision,
                        activeSectionMembership(),
                        completedBlasMembershipRevision
                ) != authoritativeForegroundSectionKeys.size();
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
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        PackedSectionMembership bound = boundSectionKeys instanceof PackedSectionMembership packed
                ? packed
                : PackedSectionMembership.copyOf(boundSectionKeys);
        int required = authoritativeForegroundSectionKeys.size();
        return required > 0
                && !hasIncompleteForegroundCoverage()
                && firstFrontBoundCoverage.matchedCount(
                        authoritativeForegroundSectionKeys,
                        authoritativeForegroundMembershipRevision,
                        bound,
                        Long.MIN_VALUE
                ) == required;
    }

    /**
     * Returns the immutable native view generation once the already-bound
     * world publication proves the same geometry and content.
     *
     * <p>A successor can become physically resident without changing the TLAS
     * topology revision: the persistent active-slot table may already contain
     * every successor primitive. In that case rebuilding an identical TLAS is
     * wasteful, but leaving the old view identity attached to the shared frame
     * prevents the presentation epoch from committing the completed work. The
     * BLAS owner is the only component that can prove both active content and
     * authoritative membership, so the device must not reconstruct this proof
     * from unrelated counters.</p>
     */
    public synchronized RendererViewState boundWorldViewPromotion(
            Set<SectionKey> boundSectionKeys,
            Map<SectionKey, Long> boundSectionContentRevisions,
            long boundViewRevision
    ) {
        Objects.requireNonNull(boundSectionKeys, "boundSectionKeys");
        Objects.requireNonNull(boundSectionContentRevisions, "boundSectionContentRevisions");
        if (!viewState.authoritative()
                || viewState.revision() <= boundViewRevision
                || authoritativeForegroundSectionKeys.isEmpty()
                || hasIncompleteForegroundCoverage()
                || boundSectionKeys.size() < authoritativeForegroundSectionKeys.size()) {
            return null;
        }
        for (SectionKey key : authoritativeForegroundSectionKeys) {
            if (!boundSectionKeys.contains(key)) {
                return null;
            }
            Long activeRevision = activeSectionContentRevisions.get(key);
            if (activeRevision == null
                    || activeRevision.longValue()
                    != SectionRevisionSnapshot.valueOrDefault(
                            boundSectionContentRevisions,
                            key,
                            Long.MIN_VALUE
                    )) {
                return null;
            }
        }
        return viewState;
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
        PackedSectionMembership authoritative = authoritativeForegroundSectionKeys;
        PackedSectionMembership sourceMembership = sourceSectionMembership();
        PackedSectionMembership queuedMembership = pendingBuilds.snapshotMembership();
        PackedSectionMembership recordingMembership = recordingSectionMembership();
        PackedSectionMembership gpuMembership = gpuInFlightSectionMembership();
        PackedSectionMembership activeMembership = activeSectionMembership();
        PackedSectionMembership boundMembership = boundSectionKeys instanceof PackedSectionMembership packed
                ? packed
                : PackedSectionMembership.copyOf(boundSectionKeys);
        long authorityRevision = authoritativeForegroundMembershipRevision;
        int source = firstFrontSourceCoverage.matchedCount(
                authoritative, authorityRevision, sourceMembership, sourceMeshMembershipRevision
        );
        int queued = firstFrontQueuedCoverage.matchedCount(
                authoritative, authorityRevision, queuedMembership, pendingBuilds.membershipRevision()
        );
        int recording = firstFrontRecordingCoverage.matchedCount(
                authoritative, authorityRevision, recordingMembership, recordingMembershipRevision
        );
        int gpu = firstFrontGpuCoverage.matchedCount(
                authoritative, authorityRevision, gpuMembership, gpuInFlightMembershipRevision
        );
        int active = firstFrontActiveCoverage.matchedCount(
                authoritative, authorityRevision, activeMembership, completedBlasMembershipRevision
        );
        int bound = firstFrontBoundCoverage.matchedCount(
                authoritative, authorityRevision, boundMembership, Long.MIN_VALUE
        );
        boolean complete = active == authoritative.size() && bound == authoritative.size();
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
         * recent per-section chain remains in the injected causality sink's bounded
         * ring, while exact stage totals survive overwrite until the terminal
         * smoke edge.
         */
        if (!diagnostics.edges().enabled()) {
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
                diagnostics.edges().elapsedMillis(),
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

    private static int matchingKeyCount(
            PackedSectionMembership required,
            PackedSectionMembership available
    ) {
        Objects.requireNonNull(required, "required");
        Objects.requireNonNull(available, "available");
        PackedSectionMembership iterated = required.size() <= available.size() ? required : available;
        PackedSectionMembership probed = iterated == required ? available : required;
        int matches = 0;
        for (SectionKey key : iterated) {
            if (probed.containsPacked(SectionPos.asLong(key.x(), key.y(), key.z()))) {
                matches++;
            }
        }
        return matches;
    }

    /**
     * Cached proof of one lifecycle stage's overlap with the authoritative foreground.
     *
     * <p>Both inputs are immutable publications. Identity plus producer revision is therefore a
     * complete cache key: stable accepts read one integer, while a real lifecycle transition pays
     * for exactly one intersection. Externally assembled collections are frozen and fully
     * validated before they can reach this proof, so internal revision trust never weakens the
     * public ownership boundary.</p>
     */
    static final class StageCoverageProof {
        private PackedSectionMembership authoritative = PackedSectionMembership.empty();
        private long authoritativeRevision = Long.MIN_VALUE;
        private PackedSectionMembership stage = PackedSectionMembership.empty();
        private long stageRevision = Long.MIN_VALUE;
        private int matchedCount;
        private long recomputations;

        int matchedCount(
                PackedSectionMembership nextAuthoritative,
                long nextAuthoritativeRevision,
                PackedSectionMembership nextStage,
                long nextStageRevision
        ) {
            Objects.requireNonNull(nextAuthoritative, "nextAuthoritative");
            Objects.requireNonNull(nextStage, "nextStage");
            if (authoritative == nextAuthoritative && stage == nextStage) {
                authoritativeRevision = nextAuthoritativeRevision;
                stageRevision = nextStageRevision;
                return matchedCount;
            }
            int transitionedCount = nextAuthoritative.transitionIntersectionCount(
                    nextStage,
                    authoritative,
                    stage,
                    matchedCount
            );
            matchedCount = transitionedCount >= 0
                    ? transitionedCount
                    : matchingKeyCount(nextAuthoritative, nextStage);
            authoritative = nextAuthoritative;
            authoritativeRevision = nextAuthoritativeRevision;
            stage = nextStage;
            stageRevision = nextStageRevision;
            recomputations++;
            return matchedCount;
        }

        long recomputations() {
            return recomputations;
        }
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

    public static final class AdaptiveBuildBudget extends RtAdaptiveBuildBudget {
        public AdaptiveBuildBudget(
                int maxBuilds,
                long maxTriangles,
                int minBuilds,
                long minTriangles,
                long targetNanos,
                long highNanos
        ) {
            super(maxBuilds, maxTriangles, minBuilds, minTriangles, targetNanos, highNanos);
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

    private final class PendingSectionBlasBuild implements AutoCloseable {
        private final RtAccelerationStructure.SectionBlasBuildSubmission submission;
        private final boolean backgroundAdmission;
        private final long sequence;
        private final Map<SectionKey, RendererFrameCausality> causalities;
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
                Map<SectionKey, RendererFrameCausality> causalities,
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
            this.causalities = Map.copyOf(Objects.requireNonNull(causalities, "causalities"));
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
                                Objects.requireNonNull(materials.get(mesh.key()), "source material"),
                                Objects.requireNonNull(this.causalities.get(mesh.key()), "section causality")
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

        private RendererFrameCausality causality(SectionKey key) {
            PendingSection section = sections.get(Objects.requireNonNull(key, "key"));
            if (section == null) {
                throw new IllegalStateException("missing pending BLAS causality for " + key);
            }
            return section.causality();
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

        private void addActiveKeysTo(PackedSectionMembership.Builder target) {
            Objects.requireNonNull(target, "target");
            for (Map.Entry<SectionKey, PendingSection> entry : sections.entrySet()) {
                if (entry.getValue().active()) {
                    SectionKey key = entry.getKey();
                    target.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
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
            if (!diagnostics.edges().verboseIoEnabled()) {
                return;
            }
            int foregroundSections = activePreferredSectionCount(preferredSectionKeys);
            if (!foregroundSubmission && foregroundSections == 0) {
                return;
            }
            MCVulkanRT.LOGGER.info(
                    "rt section BLAS lifecycle: T={}ms, sequence={}, edge={}, activeSections={}, foregroundSections={}, elapsedMs={}",
                    diagnostics.edges().elapsedMillis(),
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
                RtSceneMaterialTable.SectionMaterial material,
                RendererFrameCausality causality
        ) {
            private PendingSection {
                mesh = Objects.requireNonNull(mesh, "mesh");
                material = Objects.requireNonNull(material, "material");
                causality = Objects.requireNonNull(causality, "causality");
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
                return active
                        ? new PendingSection(mesh, false, contentRevision, sourceFlags, material, causality)
                        : this;
            }
        }
    }

    private final class PendingSectionBlasRecording implements AutoCloseable {
        private final List<SectionTriangleMesh> meshes;
        private final Map<SectionKey, Long> contentRevisions;
        private final Map<SectionKey, RendererFrameCausality> causalities;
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
                Map<SectionKey, RendererFrameCausality> causalities,
                Map<SectionKey, Integer> sourceFlags,
                Map<SectionKey, RtSceneMaterialTable.SectionMaterial> materials,
                boolean foregroundSubmission,
                long sequence
        ) {
            this.meshes = List.copyOf(Objects.requireNonNull(meshes, "meshes"));
            this.contentRevisions = Map.copyOf(Objects.requireNonNull(contentRevisions, "contentRevisions"));
            this.causalities = Map.copyOf(Objects.requireNonNull(causalities, "causalities"));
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
                    || !causalities.keySet().equals(meshKeys)
                    || !sourceFlags.keySet().equals(meshKeys)
                    || !materials.keySet().equals(meshKeys)) {
                throw new IllegalArgumentException("pending BLAS generation metadata must cover every mesh");
            }
        }

        private Map<SectionKey, Long> contentRevisions() {
            return contentRevisions;
        }

        private Map<SectionKey, RendererFrameCausality> causalities() {
            return causalities;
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
            if (!diagnostics.edges().verboseIoEnabled()) {
                return;
            }
            MCVulkanRT.LOGGER.info(
                    "rt section BLAS recording created: T={}ms, sequence={}, sections={}, activeSections={}, sectionKeyFingerprint=0x{}, activeKeys={}, foregroundAtAdmission={}, viewRevision={}, frozenKeys={}, frozenKeyFingerprint=0x{}, matchedFrozenSections={}",
                    diagnostics.edges().elapsedMillis(),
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
            if (!diagnostics.edges().verboseIoEnabled()) {
                return;
            }
            int foregroundSections = activePreferredSectionCount(preferredSectionKeys);
            if (!foregroundSubmission && foregroundSections == 0) {
                return;
            }
            MCVulkanRT.LOGGER.info(
                    "rt section BLAS lifecycle: T={}ms, sequence={}, edge=cpuRecorded, activeSections={}, foregroundSections={}, elapsedMs={}",
                    diagnostics.edges().elapsedMillis(),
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
            if (!diagnostics.edges().verboseIoEnabled()) {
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
            if (!diagnostics.edges().verboseIoEnabled()) {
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

        private boolean cancelIfQueued(ThreadPoolExecutor executor) {
            Objects.requireNonNull(executor, "executor");
            if (!(future instanceof PrioritizedBuildTask task) || !executor.getQueue().remove(task)) {
                return false;
            }
            if (!task.cancel(false)) {
                throw new IllegalStateException("removed BLAS recording task could not be cancelled");
            }
            return true;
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

        private void addActiveKeysTo(PackedSectionMembership.Builder target) {
            Objects.requireNonNull(target, "target");
            if (invalidatedAll) {
                return;
            }
            for (SectionTriangleMesh mesh : meshes) {
                SectionKey key = mesh.key();
                if (!invalidatedKeys.contains(key)) {
                    target.addPacked(SectionPos.asLong(key.x(), key.y(), key.z()));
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
        private NativeTerrainOwnership snapshot;
        private long sourceRevision = -1L;
        private long queuedRevision = -1L;
        private long recordingRevision = -1L;
        private long gpuRevision = -1L;
        private long activeRevision = -1L;
        private long boundRevision = Long.MIN_VALUE;
        private long authorityRevision = -1L;
        private long frozenSourceRevision = Long.MIN_VALUE;
        private PackedSectionMembership frozenSourceKeys = PackedSectionMembership.empty();
        private long frozenActiveRevision = Long.MIN_VALUE;
        private PackedSectionMembership frozenActiveKeys = PackedSectionMembership.empty();
        private long frozenBoundRevision = Long.MIN_VALUE;
        private PackedSectionMembership frozenBoundKeys = PackedSectionMembership.empty();
        private long frozenAuthorityRevision = Long.MIN_VALUE;
        private PackedSectionMembership frozenAuthorityKeys = PackedSectionMembership.empty();
        private long ownershipGeneration = -1L;
        private long generationSourceRevision = Long.MIN_VALUE;
        private long generationQueuedRevision = Long.MIN_VALUE;
        private long generationRecordingRevision = Long.MIN_VALUE;
        private long generationGpuRevision = Long.MIN_VALUE;
        private long generationActiveRevision = Long.MIN_VALUE;
        private long generationBoundRevision = Long.MIN_VALUE;
        private long generationAuthorityRevision = Long.MIN_VALUE;

        long observeGeneration(
                long nextSourceRevision,
                long nextQueuedRevision,
                long nextRecordingRevision,
                long nextGpuRevision,
                long nextActiveRevision,
                long nextBoundRevision,
                long nextAuthorityRevision
        ) {
            if (generationSourceRevision == nextSourceRevision
                    && generationQueuedRevision == nextQueuedRevision
                    && generationRecordingRevision == nextRecordingRevision
                    && generationGpuRevision == nextGpuRevision
                    && generationActiveRevision == nextActiveRevision
                    && generationBoundRevision == nextBoundRevision
                    && generationAuthorityRevision == nextAuthorityRevision) {
                return ownershipGeneration;
            }
            ownershipGeneration = ownershipGeneration < 0L
                    ? 0L
                    : Math.incrementExact(ownershipGeneration);
            generationSourceRevision = nextSourceRevision;
            generationQueuedRevision = nextQueuedRevision;
            generationRecordingRevision = nextRecordingRevision;
            generationGpuRevision = nextGpuRevision;
            generationActiveRevision = nextActiveRevision;
            generationBoundRevision = nextBoundRevision;
            generationAuthorityRevision = nextAuthorityRevision;
            return ownershipGeneration;
        }

        PackedSectionMembership freezeSource(PackedSectionMembership sourceKeys, long revision) {
            if (frozenSourceRevision != revision) {
                frozenSourceKeys = Objects.requireNonNull(sourceKeys, "sourceKeys");
                frozenSourceRevision = revision;
            }
            return frozenSourceKeys;
        }

        PackedSectionMembership freezeActive(PackedSectionMembership activeKeys, long revision) {
            if (frozenActiveRevision != revision) {
                frozenActiveKeys = Objects.requireNonNull(activeKeys, "activeKeys");
                frozenActiveRevision = revision;
            }
            return frozenActiveKeys;
        }

        PackedSectionMembership freezeBound(PackedSectionMembership boundKeys, long revision) {
            if (frozenBoundRevision != revision) {
                frozenBoundKeys = Objects.requireNonNull(boundKeys, "boundKeys");
                frozenBoundRevision = revision;
            }
            return frozenBoundKeys;
        }

        PackedSectionMembership freezeAuthority(PackedSectionMembership authorityKeys, long revision) {
            if (frozenAuthorityRevision != revision) {
                frozenAuthorityKeys = Objects.requireNonNull(authorityKeys, "authorityKeys");
                frozenAuthorityRevision = revision;
            }
            return frozenAuthorityKeys;
        }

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
                NativeTerrainOwnership nextSnapshot,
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

        NativeTerrainOwnership snapshot() {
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
    private final class FirstFrontBlasFlightRecorder {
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
                    diagnostics.edges().elapsedMillis(),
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
                    diagnostics.edges().elapsedMillis(),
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
            return enqueueIfUnowned(mesh, queue, Set.of(), Set.of());
        }

        boolean enqueueIfUnowned(
                SectionTriangleMesh mesh,
                RtPendingBlasBuildQueue queue,
                Set<SectionKey> urgentSectionKeys,
                Set<SectionKey> preferredSectionKeys
        ) {
            Objects.requireNonNull(mesh, "mesh");
            Objects.requireNonNull(queue, "queue");
            Objects.requireNonNull(urgentSectionKeys, "urgentSectionKeys");
            Objects.requireNonNull(preferredSectionKeys, "preferredSectionKeys");
            if (queue.owns(mesh) || asyncOwners.get(mesh.key()) == mesh) {
                return false;
            }
            queue.enqueue(mesh, urgentSectionKeys, preferredSectionKeys);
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
            PackedSectionMembership sectionMembership,
            SectionRevisionSnapshot sectionContentRevisions,
            SectionCausalitySnapshot sectionCausalities,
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
                    PackedSectionMembership.canonicalDistinct(sectionKeys),
                    zeroRevisions(sectionKeys),
                    SectionCausalitySnapshot.constant(
                            SectionRevisionSnapshot.constant(sectionKeys, 0L),
                            RendererFrameCausality.untraced(0L)
                    ),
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
                    PackedSectionMembership.canonicalDistinct(sectionKeys),
                    zeroRevisions(sectionKeys),
                    SectionCausalitySnapshot.constant(
                            SectionRevisionSnapshot.constant(sectionKeys, 0L),
                            RendererFrameCausality.untraced(0L)
                    ),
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
            sectionMembership = Objects.requireNonNull(sectionMembership, "sectionMembership");
            if (!sectionMembership.canonicalOrder()) {
                throw new IllegalArgumentException("section coverage membership must be canonical");
            }
            sectionContentRevisions = Objects.requireNonNull(
                    sectionContentRevisions,
                    "sectionContentRevisions"
            );
            sectionCausalities = Objects.requireNonNull(sectionCausalities, "sectionCausalities");
            instances = List.copyOf(instances);
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            if (revision < 0L || resourceRevision < 0L || materialRevision < 0L) {
                throw new IllegalArgumentException("scene and resource revisions must not be negative");
            }
            if (sectionContentRevisions.size() != sectionMembership.size()) {
                throw new IllegalArgumentException("section content revision count must match section keys");
            }
            if (sectionCausalities.membership() != sectionContentRevisions.membership()
                    && !sectionCausalities.membership().equals(sectionContentRevisions.membership())) {
                throw new IllegalArgumentException("section causalities must exactly cover section revisions");
            }
            sectionCausalities = sectionCausalities.membership() == sectionContentRevisions.membership()
                    ? sectionCausalities
                    : sectionCausalities.rebase(sectionContentRevisions);
            if (sectionContentRevisions.membership() != sectionMembership
                    && !sectionContentRevisions.membership().equals(sectionMembership)) {
                throw new IllegalArgumentException("section content revisions must exactly cover section keys");
            }
            /* The revision publication is the downstream owner of this exact coverage generation. */
            sectionMembership = sectionContentRevisions.membership();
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

        public List<SectionKey> sectionKeys() {
            return sectionMembership.orderedKeys();
        }

        public boolean hasPendingSectionBuilds() {
            return pendingSectionBuilds > 0;
        }

        private static SectionRevisionSnapshot zeroRevisions(List<SectionKey> keys) {
            return SectionRevisionSnapshot.constant(keys, 0L);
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

    /**
     * Immutable ownership boundary for one active TLAS publication.
     *
     * <p>A topology refresh builds mutable work lists once, freezes them here,
     * then shares those exact lists with material-only refreshes and TLAS input
     * consumers.  The former record copied every list again when a material-only
     * update reused an already immutable publication; at a 32-section view that
     * produced several megabytes of main-thread garbage per legitimate BLAS
     * completion.  This class makes the one freezing owner explicit.</p>
     */
    private static final class ActiveViewSnapshot {
        private final List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries;
        private final List<RtFarFieldBlasCache.ActiveCell> farFieldCells;
        private final List<RtSectionInstanceAdmission.FarFieldCell> admittedFarFieldCells;
        private final PackedSectionMembership coveredSections;
        private final List<RtAccelerationStructure.TlasInstance> instances;
        private final int instanceLayoutHash;
        private final int uncoveredSections;

        private ActiveViewSnapshot(
                List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries,
                List<RtFarFieldBlasCache.ActiveCell> farFieldCells,
                List<RtSectionInstanceAdmission.FarFieldCell> admittedFarFieldCells,
                PackedSectionMembership coveredSections,
                List<RtAccelerationStructure.TlasInstance> instances,
                int instanceLayoutHash,
                int uncoveredSections
        ) {
            this.baseEntries = baseEntries;
            this.farFieldCells = farFieldCells;
            this.admittedFarFieldCells = admittedFarFieldCells;
            this.coveredSections = coveredSections;
            this.instances = instances;
            this.instanceLayoutHash = instanceLayoutHash;
            this.uncoveredSections = uncoveredSections;
            validate();
        }

        private static ActiveViewSnapshot freeze(
                List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries,
                List<RtFarFieldBlasCache.ActiveCell> farFieldCells,
                List<RtSectionInstanceAdmission.FarFieldCell> admittedFarFieldCells,
                PackedSectionMembership coveredSections,
                List<RtAccelerationStructure.TlasInstance> instances,
                int instanceLayoutHash,
                int uncoveredSections
        ) {
            return new ActiveViewSnapshot(
                    Collections.unmodifiableList(baseEntries),
                    Collections.unmodifiableList(farFieldCells),
                    admittedFarFieldCells,
                    Objects.requireNonNull(coveredSections, "coveredSections"),
                    Collections.unmodifiableList(instances),
                    instanceLayoutHash,
                    uncoveredSections
            );
        }

        private static ActiveViewSnapshot empty() {
            return new ActiveViewSnapshot(
                    List.of(), List.of(), List.of(), PackedSectionMembership.empty(), List.of(), 0, 0
            );
        }

        private void validate() {
            if (!coveredSections.canonicalOrder()) {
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

        private List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries() {
            return baseEntries;
        }

        private List<RtFarFieldBlasCache.ActiveCell> farFieldCells() {
            return farFieldCells;
        }

        private List<RtSectionInstanceAdmission.FarFieldCell> admittedFarFieldCells() {
            return admittedFarFieldCells;
        }

        private PackedSectionMembership coveredSections() {
            return coveredSections;
        }

        private List<RtAccelerationStructure.TlasInstance> instances() {
            return instances;
        }

        private int instanceLayoutHash() {
            return instanceLayoutHash;
        }

        private int uncoveredSections() {
            return uncoveredSections;
        }
    }

    private record ActiveViewTlasInstances(
            List<RtAccelerationStructure.TlasInstance> instances,
            int instanceLayoutHash
    ) {
        private static ActiveViewTlasInstances freeze(
                List<RtAccelerationStructure.TlasInstance> immutableInstances,
                int instanceLayoutHash
        ) {
            return new ActiveViewTlasInstances(immutableInstances, instanceLayoutHash);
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
