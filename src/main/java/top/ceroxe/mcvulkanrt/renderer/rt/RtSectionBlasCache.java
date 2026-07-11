package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.RendererViewState;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;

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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Renderer section mesh 到 Vulkan BLAS 的第一层生产缓存。
 *
 * <p>这个缓存只持有已经 build 完成的 BLAS storage。vertex/index upload buffer 和 scratch
 * buffer 都是构建过程临时资源，会在同步提交完成后立即释放。入站 mesh 先进入有预算的
 * pending queue：世界初次加载可能一次带来数千个 section，直接在 render thread 上同步
 * build 会造成秒级卡死；分帧推进可以让当前同步 Vulkan 提交流程保持简单，同时把最危险的
 * stall 面积压到一个明确、可调的预算边界内。</p>
 */
final class RtSectionBlasCache implements AutoCloseable {
    private static final int DEFAULT_MAX_BUILDS_PER_FRAME = 128;
    private static final long DEFAULT_MAX_TRIANGLES_PER_FRAME = 3_072_000L;
    private static final int DEFAULT_MAX_ASYNC_BUILDS_IN_FLIGHT = 12;
    private static final int DEFAULT_MAX_ASYNC_BUILD_SECTIONS_IN_FLIGHT = 512;
    private static final long DEFAULT_MAX_ASYNC_BUILD_BYTES_IN_FLIGHT = 1024L * 1024L * 1024L;
    private static final int FOREGROUND_ASYNC_BUILD_RESERVE_BATCHES = 1;
    private static final int FOREGROUND_ASYNC_BUILD_RESERVE_SECTIONS = 64;
    private static final long FOREGROUND_ASYNC_BUILD_RESERVE_BYTES = 64L * 1024L * 1024L;
    private static final long TARGET_BUILD_NANOS = 4_000_000L;
    private static final long HIGH_BUILD_NANOS = 8_000_000L;
    private static final int MIN_ADAPTIVE_BUILDS_PER_FRAME = 1;
    private static final long MIN_ADAPTIVE_TRIANGLES_PER_FRAME = 12_000L;
    private static final int WARMUP_BUILD_DIVISOR = 4;
    private static final int MIN_WARMUP_BUILDS = 8;
    private static final int MAX_WARMUP_BUILDS = 32;
    private static final long WARMUP_TRIANGLE_DIVISOR = 4L;
    private static final long MAX_WARMUP_TRIANGLES = 768_000L;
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
    private final int maxAsyncBuildsInFlight;
    private final int maxAsyncBuildSectionsInFlight;
    private final long maxAsyncBuildBytesInFlight;
    private final int maxPendingSections;
    private final long maxPendingBytes;
    private final int maxCachedSections;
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
    private final PendingBuildQueue pendingBuilds;
    private final PendingBuildOwnership pendingBuildOwnership = new PendingBuildOwnership();
    private final Map<SectionKey, RtAccelerationStructure> sections = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<SectionKey, Integer> sectionTriangleCounts = new HashMap<>();
    private final Map<SectionKey, Long> sectionBlasStorageBytes = new HashMap<>();
    private final Map<SectionKey, RtSceneMaterialTable.SectionMaterial> sectionMaterials = new HashMap<>();
    private final Map<SectionKey, RtSceneMaterialTable.SectionMaterial> sourceMeshMaterials = new HashMap<>();
    private final Map<SectionKey, SectionTriangleMesh> sectionSourceMeshes = new HashMap<>();
    private final Map<SectionKey, Long> sectionGeometryGenerations = new HashMap<>();
    private final Map<SectionKey, Long> sectionMaterialGenerations = new HashMap<>();
    private final MaterialSlotAllocator<SectionKey> materialSlots = new MaterialSlotAllocator<>();
    private final RtSectionInstanceAdmission instanceAdmission;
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
    private final ExecutorService asyncBuildSubmissionExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "MCVulkanRT-SectionBlasSubmit");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    private RendererViewState viewState = RendererViewState.allResident();
    private Set<SectionKey> foregroundBuildSectionKeys = Set.of();
    private ActiveViewSnapshot cachedActiveView = ActiveViewSnapshot.empty();
    private List<ActiveInstanceIdentity> activeInstanceIdentities = List.of();
    private RtSceneMaterialTable.Snapshot cachedBaseMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
    private RtSceneMaterialTable.Snapshot cachedFarFieldMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
    private RtSceneMaterialTable.Snapshot cachedComposedMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
    private long cachedActiveViewGeometryRevision = -1L;
    private long cachedActiveViewMaterialRevision = -1L;
    private long cachedRendererViewRevision = -1L;
    private long appliedBatches;
    private long buildPasses;
    private long budgetLimitedPasses;
    private long asyncBuildSubmissions;
    private long asyncBuildCompletions;
    private long asyncBuildPollsNotReady;
    private long asyncBuildResultDiscards;
    private long asyncBuildCloseWaits;
    private long asyncBuildBlockedPasses;
    private long foregroundPriorityBuilds;
    private long backgroundBuildReservationDeferrals;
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
    private int lastBuildBatchSections;
    private long lastBuildBatchTriangles;
    private long geometryRevision;
    private long sceneRevision;
    private long materialRevision;
    private long sourceGeneration;
    private boolean closed;

    RtSectionBlasCache(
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
        this.maxAsyncBuildsInFlight = maxAsyncBuildsInFlight;
        this.maxAsyncBuildSectionsInFlight = maxAsyncBuildSectionsInFlight;
        this.maxAsyncBuildBytesInFlight = maxAsyncBuildBytesInFlight;
        this.maxPendingSections = maxPendingSections;
        this.maxPendingBytes = maxPendingBytes;
        this.maxCachedSections = maxCachedSections;
        this.maxCachedBytes = maxCachedBytes;
        this.adaptiveBuildBudget = new AdaptiveBuildBudget(
                maxBuildsPerFrame,
                maxTrianglesPerFrame,
                MIN_ADAPTIVE_BUILDS_PER_FRAME,
                Math.min(maxTrianglesPerFrame, MIN_ADAPTIVE_TRIANGLES_PER_FRAME),
                TARGET_BUILD_NANOS,
                HIGH_BUILD_NANOS
        );
        this.pendingBuilds = new PendingBuildQueue(maxPendingSections, maxPendingBytes);
        this.instanceAdmission = new RtSectionInstanceAdmission(
                maxViewInstances,
                maxFarFieldInstances,
                viewInstanceRetentionMargin,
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

    synchronized void enqueue(
            Collection<SectionTriangleMesh> builtMeshes,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        LinkedHashMap<SectionKey, SectionTriangleMesh> meshesByKey = new LinkedHashMap<>();
        for (SectionTriangleMesh mesh : builtMeshes) {
            meshesByKey.put(mesh.key(), mesh);
        }
        enqueue(meshesByKey, Map.of(), removedSectionKeys, fullResyncRequested);
    }

    synchronized void enqueue(
            Map<SectionKey, SectionTriangleMesh> builtMeshes,
            Map<SectionKey, Integer> sectionSourceFlags,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        Objects.requireNonNull(builtMeshes, "builtMeshes");
        Objects.requireNonNull(sectionSourceFlags, "sectionSourceFlags");
        Objects.requireNonNull(removedSectionKeys, "removedSectionKeys");
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }

        if (fullResyncRequested) {
            invalidatePendingAsyncBuilds();
            pendingBuilds.clear();
            farFieldBlasCache.clear(revisionSink());
            long safeAfterRevision = advanceResourceRevision();
            retireAllSections(safeAfterRevision);
            sections.clear();
            sectionTriangleCounts.clear();
            sectionBlasStorageBytes.clear();
            sectionMaterials.clear();
            sourceMeshMaterials.clear();
            sectionSourceMeshes.clear();
            sectionGeometryGenerations.clear();
            sectionMaterialGenerations.clear();
            clearMaterialSlots();
            cachedTriangles = 0L;
            cachedBlasBytes = 0L;
            cachedSourceMeshBytes = 0L;
            fullResyncClears++;
            materialRevision++;
        } else {
            removeSections(removedSectionKeys);
        }

        for (SectionTriangleMesh mesh : builtMeshes.values()) {
            if (updateMaterialForCompatibleResidentGeometry(mesh)) {
                continue;
            }
            enqueueOrRemoveEmptyMesh(mesh, sectionSourceFlags.getOrDefault(mesh.key(), 0));
        }

        if (fullResyncRequested || !builtMeshes.isEmpty() || !removedSectionKeys.isEmpty()) {
            appliedBatches++;
        }
    }

    synchronized void acceptViewState(RendererViewState nextViewState) {
        Objects.requireNonNull(nextViewState, "nextViewState");
        if (viewState.equals(nextViewState)) {
            return;
        }
        viewState = nextViewState;
        foregroundBuildSectionKeys = nextViewState.authoritative()
                ? Collections.unmodifiableSet(new LinkedHashSet<>(nextViewState.visibleSectionKeys()))
                : Set.of();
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
        }
        if (nextViewState.authoritative() && !sectionSourceMeshes.isEmpty()) {
            RtSectionInstanceAdmission.Admission desiredAdmission = instanceAdmission.plan(
                    nextViewState,
                    sectionSourceMeshes.keySet(),
                    sectionSourceMeshes.keySet()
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

    synchronized void processFrameBudget() {
        processFrameBudget(Long.MAX_VALUE);
    }

    synchronized void processFrameBudget(long maxElapsedNanos) {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }
        if (maxElapsedNanos <= 0L) {
            throw new IllegalArgumentException("maxElapsedNanos must be positive");
        }

        long passStartNanos = System.nanoTime();
        pollPendingAsyncRecordings(passStartNanos, maxElapsedNanos);
        pollPendingAsyncBuilds(passStartNanos, maxElapsedNanos);

        AdaptiveBuildBudget.Limits limits = adaptiveBuildBudget.currentLimits();
        int submittedInPass = 0;
        long trianglesSubmittedInPass = 0L;
        while (!pendingBuilds.isEmpty()
                && submittedInPass < limits.maxBuilds()
                && withinFrameBudget(passStartNanos, maxElapsedNanos, submittedInPass)) {
            boolean foregroundPending = hasPendingForegroundBuilds();
            if (!asyncBuildCapacityAvailable(foregroundPending)) {
                if (!foregroundPending) {
                    backgroundBuildReservationDeferrals++;
                }
                break;
            }
            List<SectionTriangleMesh> buildBatch = drainBuildBatch(
                    limits,
                    submittedInPass,
                    trianglesSubmittedInPass,
                    foregroundBuildSectionKeys
            );
            if (buildBatch.isEmpty()) {
                break;
            }
            List<SectionTriangleMesh> submittedMeshes = submitAsyncBuildBatch(buildBatch);
            submittedInPass += submittedMeshes.size();
            for (SectionTriangleMesh mesh : submittedMeshes) {
                trianglesSubmittedInPass += mesh.triangleCount();
            }
        }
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

        activeViewSnapshot();
        long elapsedNanos = System.nanoTime() - passStartNanos;
        long farFieldBudgetNanos = maxElapsedNanos == Long.MAX_VALUE
                ? Long.MAX_VALUE
                : Math.max(1L, maxElapsedNanos - Math.min(maxElapsedNanos, elapsedNanos));
        farFieldBlasCache.processFrameBudget(
                sectionSourceMeshes,
                revisionSink(),
                farFieldBudgetNanos
        );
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

    synchronized String summary(String name) {
        return name
                + "{cachedSections=" + sections.size()
                + ", activeViewSections=" + activeViewSnapshot().coveredSectionKeys().size()
                + ", activeBaseInstances=" + activeViewSnapshot().baseEntries().size()
                + ", activeFarFieldInstances=" + activeViewSnapshot().farFieldCells().size()
                + ", uncoveredViewSections=" + activeViewSnapshot().uncoveredSections()
                + ", requestedViewSections=" + viewState.visibleSectionKeys().size()
                + ", authoritativeView=" + viewState.authoritative()
                + ", viewRevision=" + viewState.revision()
                + ", sceneRevision=" + sceneRevision
                + ", pendingSections=" + pendingBuilds.size()
                + ", pendingForegroundSections=" + pendingBuilds.preferredCount(foregroundBuildSectionKeys)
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
                + ", asyncBuildCompletions=" + asyncBuildCompletions
                + ", asyncBuildPollsNotReady=" + asyncBuildPollsNotReady
                + ", asyncBuildResultDiscards=" + asyncBuildResultDiscards
                + ", asyncBuildCloseWaits=" + asyncBuildCloseWaits
                + ", asyncBuildBlockedPasses=" + asyncBuildBlockedPasses
                + ", foregroundPriorityBuilds=" + foregroundPriorityBuilds
                + ", backgroundBuildReservationDeferrals=" + backgroundBuildReservationDeferrals
                + ", builtSections=" + builtSections
                + ", removedSections=" + removedSections
                + ", emptyMeshes=" + emptyMeshes
                + ", cachedTriangles=" + cachedTriangles
                + ", cachedBlasBytes=" + cachedBlasBytes
                + ", cachedSourceMeshBytes=" + cachedSourceMeshBytes
                + ", materialSlots=" + materialSlots.slotCount()
                + ", activeMaterialSlots=" + materialSlots.activeSlotCount()
                + ", freeMaterialSlots=" + materialSlots.freeSlotCount()
                + ", reusedMaterialSlots=" + materialSlots.reusedSlotAllocations()
                + ", materialFaceCapacity=" + materialSlots.faceCapacity()
                + ", materialFaceFreeRanges=" + materialSlots.freeFaceRangeCount()
                + ", materialFaceFreeCapacity=" + materialSlots.freeFaceCapacity()
                + ", reusedMaterialFaceRanges=" + materialSlots.reusedFaceRangeAllocations()
                + ", movedMaterialFaceRanges=" + materialSlots.movedFaceRangeAllocations()
                + ", tailExtendedMaterialFaceRanges=" + materialSlots.tailExtendedFaceRangeAllocations()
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
                + ", geometryRevision=" + geometryRevision
                + ", materialRevision=" + materialRevision
                + ", enqueuedSections=" + pendingBuilds.enqueuedSections()
                + ", replacedPendingSections=" + pendingBuilds.replacedSections()
                + ", cancelledPendingSections=" + pendingBuilds.cancelledSections()
                + ", evictedPendingSections=" + pendingBuilds.evictedSections()
                + ", maxBuildsPerFrame=" + maxBuildsPerFrame
                + ", maxTrianglesPerFrame=" + maxTrianglesPerFrame
                + ", maxAsyncBuildsInFlight=" + maxAsyncBuildsInFlight
                + ", maxAsyncBuildSectionsInFlight=" + maxAsyncBuildSectionsInFlight
                + ", maxAsyncBuildBytesInFlight=" + maxAsyncBuildBytesInFlight
                + ", adaptiveMaxBuildsPerFrame=" + adaptiveBuildBudget.currentLimits().maxBuilds()
                + ", adaptiveMaxTrianglesPerFrame=" + adaptiveBuildBudget.currentLimits().maxTriangles()
                + ", configuredMaxPendingSections=" + maxPendingSections
                + ", effectiveMaxPendingSections=" + pendingBuilds.sectionCapacity()
                + ", maxPendingBytes=" + maxPendingBytes
                + ", maxCachedSections=" + maxCachedSections
                + ", maxCachedBytes=" + maxCachedBytes
                + ", maxCachedSourceMeshBytes=" + maxCachedSourceMeshBytes
                + ", fullResyncClears=" + fullResyncClears
                + ", " + farFieldBlasCache.summary()
                + "}";
    }

    synchronized void releaseRetiredBlasesThrough(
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

        ActiveViewSnapshot activeView = activeViewSnapshot();
        List<RtAccelerationStructure.TlasInstance> instances = new ArrayList<>(
                activeView.baseEntries().size() + activeView.farFieldCells().size()
        );
        for (Map.Entry<SectionKey, RtAccelerationStructure> entry : activeView.baseEntries()) {
            Integer materialSlot = materialSlots.slotFor(entry.getKey());
            if (materialSlot == null) {
                throw new IllegalStateException("missing RT section material slot for " + entry.getKey());
            }
            instances.add(RtAccelerationStructure.TlasInstance.section(
                    entry.getKey(),
                    entry.getValue().deviceAddress(),
                    materialSlot
            ));
            RtSceneMaterialTable.SectionMaterial material = sectionMaterials.get(entry.getKey());
            if (material == null) {
                throw new IllegalStateException("missing RT section material for " + entry.getKey());
            }
            if (!sectionSourceMeshes.containsKey(entry.getKey())) {
                throw new IllegalStateException("missing RT section source mesh for " + entry.getKey());
            }
        }
        int farFieldMaterialSlotOffset = materialSlots.slotCount();
        for (RtFarFieldBlasCache.ActiveCell farFieldCell : activeView.farFieldCells()) {
            RtFarFieldProxyMeshBuilder.ProxyMesh proxyMesh = farFieldCell.proxyMesh();
            instances.add(new RtAccelerationStructure.TlasInstance(
                    farFieldCell.blas().deviceAddress(),
                    proxyMesh.originBlockX(),
                    proxyMesh.originBlockY(),
                    proxyMesh.originBlockZ(),
                    Math.addExact(farFieldMaterialSlotOffset, farFieldCell.materialSlot())
            ));
        }
        int instanceLayoutHash = sectionInstanceLayoutHash(instances, activeView.coveredSectionKeys());
        RtSceneMaterialTable.Snapshot previousBaseMaterialSnapshot = cachedBaseMaterialSnapshot;
        RtSceneMaterialTable.Snapshot baseMaterialSnapshot = snapshotBaseMaterial(instanceLayoutHash);
        RtSceneMaterialTable.Snapshot farFieldMaterialSnapshot = farFieldBlasCache.materialSnapshot(materialRevision);
        RtSceneMaterialTable.Snapshot materialSnapshot;
        if (farFieldMaterialSnapshot.sectionCount() == 0) {
            materialSnapshot = baseMaterialSnapshot;
        } else {
            materialSnapshot = RtSceneMaterialTable.Snapshot.composeIncremental(
                    cachedComposedMaterialSnapshot,
                    previousBaseMaterialSnapshot,
                    baseMaterialSnapshot,
                    cachedFarFieldMaterialSnapshot,
                    farFieldMaterialSnapshot,
                    materialRevision,
                    instanceLayoutHash
            );
        }
        cachedFarFieldMaterialSnapshot = farFieldMaterialSnapshot;
        cachedComposedMaterialSnapshot = materialSnapshot;

        return new TlasBuildInput(
                sceneRevision,
                geometryRevision,
                viewState,
                activeView.coveredSectionKeys(),
                instances,
                materialSnapshot,
                Math.addExact(
                        Math.addExact(pendingSectionBuildCount(), farFieldBlasCache.pendingDesiredBuilds()),
                        activeView.uncoveredSections()
                ),
                pendingSectionBuildTriangles(),
                Math.addExact(cachedTriangles, farFieldBlasCache.activeTriangles()),
                activeView.baseEntries().size(),
                activeView.farFieldCells().size(),
                activeView.uncoveredSections()
        );
    }

    private ActiveViewSnapshot activeViewSnapshot() {
        if (cachedActiveViewGeometryRevision == geometryRevision
                && cachedActiveViewMaterialRevision == materialRevision
                && cachedRendererViewRevision == viewState.revision()) {
            return cachedActiveView;
        }
        RtSectionInstanceAdmission.Admission admission = instanceAdmission.plan(
                viewState,
                sectionSourceMeshes.keySet(),
                sections.keySet()
        );
        farFieldBlasCache.reconcile(
                admission.farFieldCells(),
                sectionSourceMeshes,
                sectionGeometryGenerations,
                sectionMaterialGenerations,
                revisionSink()
        );

        List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries = new ArrayList<>();
        for (SectionKey key : admission.baseSections()) {
            RtAccelerationStructure blas = sections.get(key);
            if (blas != null) {
                baseEntries.add(Map.entry(key, blas));
            }
        }
        Comparator<Map.Entry<SectionKey, RtAccelerationStructure>> stableSlotOrder =
                Comparator.comparingInt(entry -> {
            Integer slot = materialSlots.slotFor(entry.getKey());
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
            Integer materialSlot = materialSlots.slotFor(entry.getKey());
            if (materialSlot == null) {
                throw new IllegalStateException("missing RT section material slot for " + entry.getKey());
            }
            nextIdentities.add(new ActiveInstanceIdentity(
                    entry.getKey(),
                    entry.getValue().deviceAddress(),
                    materialSlot
            ));
            coveredSectionKeys.add(entry.getKey());
        }
        int farFieldMaterialSlotOffset = materialSlots.slotCount();
        for (RtFarFieldBlasCache.ActiveCell farFieldCell : farFieldCells) {
            nextIdentities.add(new ActiveInstanceIdentity(
                    farFieldCell.cell().key(),
                    farFieldCell.blas().deviceAddress(),
                    Math.addExact(farFieldMaterialSlotOffset, farFieldCell.materialSlot())
            ));
            coveredSectionKeys.addAll(farFieldCell.cell().sourceSections());
        }
        List<ActiveInstanceIdentity> immutableIdentities = List.copyOf(nextIdentities);
        if (!immutableIdentities.equals(activeInstanceIdentities)) {
            activeInstanceIdentities = immutableIdentities;
            sceneRevision++;
        }
        int uncoveredSections = uncoveredAuthoritativeViewSections(
                viewState,
                sectionSourceMeshes.keySet(),
                coveredSectionKeys
        );
        cachedActiveView = new ActiveViewSnapshot(
                baseEntries,
                farFieldCells,
                coveredSectionKeys,
                uncoveredSections
        );
        cachedActiveViewGeometryRevision = geometryRevision;
        cachedActiveViewMaterialRevision = materialRevision;
        cachedRendererViewRevision = viewState.revision();
        return cachedActiveView;
    }

    static int uncoveredAuthoritativeViewSections(
            RendererViewState viewState,
            Set<SectionKey> residentSectionKeys,
            List<SectionKey> coveredSectionKeys
    ) {
        if (!viewState.authoritative()) {
            return 0;
        }
        Set<SectionKey> covered = Set.copyOf(coveredSectionKeys);
        int uncovered = 0;
        for (SectionKey visibleSectionKey : viewState.visibleSectionKeys()) {
            if (residentSectionKeys.contains(visibleSectionKey) && !covered.contains(visibleSectionKey)) {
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

    synchronized TlasBuildStats snapshotTlasBuildStats() {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }

        ActiveViewSnapshot activeView = activeViewSnapshot();
        int activeInstances = Math.addExact(activeView.baseEntries().size(), activeView.farFieldCells().size());
        return new TlasBuildStats(
                sceneRevision,
                geometryRevision,
                materialRevision,
                activeInstances,
                Math.addExact(
                        Math.addExact(pendingSectionBuildCount(), farFieldBlasCache.pendingDesiredBuilds()),
                        activeView.uncoveredSections()
                ),
                pendingSectionBuildTriangles(),
                Math.addExact(cachedTriangles, farFieldBlasCache.activeTriangles())
        );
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

    private void enqueueOrRemoveEmptyMesh(SectionTriangleMesh mesh, int sourceFlags) {
        Objects.requireNonNull(mesh, "mesh");
        if (mesh.triangleCount() == 0) {
            invalidatePendingAsyncBuild(mesh.key());
            emptyMeshes++;
            pendingBuilds.cancel(mesh.key());
            removeSection(mesh.key());
            return;
        }
        SectionTriangleMesh previous = sectionSourceMeshes.get(mesh.key());
        RtSceneMaterialTable.SectionMaterial material = RtSceneMaterialTable.SectionMaterial.fromMesh(mesh);
        boolean materialChanged = !material.equals(sourceMeshMaterials.get(mesh.key()));
        boolean pureStreaming = (sourceFlags & top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch.SOURCE_CHUNK_STREAMING) != 0
                && (sourceFlags & ~top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch.SOURCE_CHUNK_STREAMING) == 0;
        boolean buildEligible = !viewState.authoritative()
                || !pureStreaming
                || foregroundBuildSectionKeys.contains(mesh.key());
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
            if (buildEligible
                    && !sections.containsKey(mesh.key())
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
        if (buildEligible) {
            pendingBuilds.enqueue(mesh);
        }
    }

    static boolean sameExactBlasGeneration(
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
        RtSceneMaterialTable.SectionMaterial material = RtSceneMaterialTable.SectionMaterial.fromMesh(mesh);
        invalidatePendingAsyncBuild(mesh.key());
        pendingBuilds.cancel(mesh.key());
        if (material.equals(sectionMaterials.get(mesh.key()))) {
            return true;
        }
        recordSourceMesh(mesh, false, true);
        sourceMeshMaterials.put(mesh.key(), material);
        sectionMaterials.put(mesh.key(), material);
        updateMaterialSlot(mesh.key(), material);
        materialRevision++;
        return true;
    }

    private List<SectionTriangleMesh> submitAsyncBuildBatch(List<SectionTriangleMesh> meshes) {
        List<SectionTriangleMesh> claimedMeshes = pendingBuildOwnership.claimAsync(meshes);
        if (claimedMeshes.isEmpty()) {
            return List.of();
        }
        PendingSectionBlasRecording recording = new PendingSectionBlasRecording(claimedMeshes);
        try {
            recording.start(asyncBuildSubmissionExecutor.submit(() -> {
                long submitStart = System.nanoTime();
                RtAccelerationStructure.SectionBlasBuildSubmission submission =
                        RtAccelerationStructure.submitSectionBlasBatchAsync(
                                device,
                                allocator,
                                commandContext,
                                scratchAlignmentBytes,
                                recording.meshes()
                        );
                return new SubmittedSectionBlasBuild(submission, System.nanoTime() - submitStart);
            }));
            pendingAsyncRecordings.add(recording);
            asyncBuildSubmissions++;
            return claimedMeshes;
        } catch (RuntimeException | Error ex) {
            pendingBuildOwnership.releaseAsync(claimedMeshes);
            throw ex;
        }
    }

    private void pollPendingAsyncRecordings(long passStartNanos, long maxElapsedNanos) {
        Iterator<PendingSectionBlasRecording> iterator = pendingAsyncRecordings.iterator();
        int completedRecordings = 0;
        while (iterator.hasNext()) {
            if (!withinFrameBudget(passStartNanos, maxElapsedNanos, completedRecordings)) {
                break;
            }
            PendingSectionBlasRecording recording = iterator.next();
            if (!recording.isDone()) {
                break;
            }
            SubmittedSectionBlasBuild submitted;
            try {
                submitted = recording.complete();
            } catch (RuntimeException | Error ex) {
                pendingBuildOwnership.releaseAsync(recording.meshes());
                throw ex;
            }
            iterator.remove();
            PendingSectionBlasBuild pending = new PendingSectionBlasBuild(submitted.submission(), recording.meshes());
            recording.applyInvalidations(pending);
            pendingAsyncBuilds.add(pending);
            recordBuildBatchTelemetry(recording.meshes(), submitted.submitElapsedNanos());
            adaptiveBuildBudget.recordBuild(submitted.submitElapsedNanos(), hasAnyPendingSectionBuilds());
            completedRecordings++;
        }
    }

    private void pollPendingAsyncBuilds(long passStartNanos, long maxElapsedNanos) {
        Iterator<PendingSectionBlasBuild> iterator = pendingAsyncBuilds.iterator();
        int appliedResults = 0;
        while (iterator.hasNext()) {
            PendingSectionBlasBuild pending = iterator.next();
            if (!pending.hasCompletedResults()) {
                RtAccelerationStructure.CompletedSectionBlasBuild completed = pending.submission().completeIfReady();
                if (completed == null) {
                    asyncBuildPollsNotReady++;
                    break;
                }
                pending.complete(completed);
                recordAsyncBuildLatencyTelemetry(completed.elapsedNanos());
                asyncBuildCompletions++;
            }

            while (pending.hasCompletedResults()
                    && withinFrameBudget(passStartNanos, maxElapsedNanos, appliedResults)) {
                try {
                    applyNextCompletedAsyncBuildResult(pending);
                } catch (RuntimeException ex) {
                    iterator.remove();
                    pendingBuildOwnership.releaseAsync(pending.meshes());
                    try {
                        pending.close();
                    } catch (RuntimeException closeFailure) {
                        ex.addSuppressed(closeFailure);
                    }
                    throw ex;
                }
                appliedResults++;
            }
            if (pending.hasCompletedResults()) {
                break;
            }
            iterator.remove();
        }
    }

    private List<SectionTriangleMesh> drainBuildBatch(
            AdaptiveBuildBudget.Limits limits,
            int submittedInPass,
            long trianglesSubmittedInPass,
            Set<SectionKey> foregroundSectionKeys
    ) {
        int remainingBuilds = Math.min(
                limits.maxBuilds() - submittedInPass,
                maxAsyncBuildSectionsInFlight - pendingAsyncRetainedSectionCount()
        );
        long remainingTriangles = limits.maxTriangles() - trianglesSubmittedInPass;
        long remainingBytes = maxAsyncBuildBytesInFlight - pendingAsyncRetainedBuildBytes();
        if (remainingBuilds <= 0 || remainingTriangles <= 0L || remainingBytes <= 0L) {
            return List.of();
        }

        List<SectionTriangleMesh> buildBatch = new ArrayList<>(remainingBuilds);
        long trianglesInBatch = 0L;
        long bytesInBatch = 0L;
        while (buildBatch.size() < remainingBuilds) {
            SectionTriangleMesh mesh = pendingBuilds.pollNext(
                    buildBatch.size(),
                    trianglesInBatch,
                    remainingBuilds,
                    remainingTriangles,
                    bytesInBatch,
                    remainingBytes,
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
        if (pending.resultWasInvalidated(result.mesh().key())
                || currentSourceMesh == null
                || !baseGeometryMatches(currentSourceMesh, result.mesh())) {
            result.blas().close();
            asyncBuildResultDiscards++;
        } else {
            replaceSectionBlas(result.mesh(), result.blas());
        }
        pending.markCompletedResultApplied(result.mesh().key());
        pendingBuildOwnership.releaseAsync(result.mesh());
    }

    private void replaceSectionBlas(SectionTriangleMesh mesh, RtAccelerationStructure blas) {
        SectionKey key = mesh.key();
        RtAccelerationStructure previous = sections.get(key);
        Integer previousTriangles = sectionTriangleCounts.get(key);
        Long previousStorageBytes = sectionBlasStorageBytes.get(key);
        if (previous != null) {
            retireSectionBlas(key, geometryRevision + 1L, previous);
        }

        sections.put(key, blas);
        sectionTriangleCounts.put(key, mesh.triangleCount());
        sectionBlasStorageBytes.put(key, blas.storageBytes());
        RtSceneMaterialTable.SectionMaterial material = sourceMeshMaterials.get(key);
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
        materialSlots.update(key, material);
    }

    private void recordSourceMesh(
            SectionTriangleMesh mesh,
            boolean forceProxyGeometryGeneration,
            boolean materialChanged
    ) {
        SectionTriangleMesh previous = sectionSourceMeshes.put(mesh.key(), mesh);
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
            cachedSourceMeshBytes = Math.max(0L, cachedSourceMeshBytes - removed.estimatedBytes());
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
        return MaterialSlotAllocator.grownFaceCapacity(currentCapacity, requiredFaces);
    }

    private void tombstoneMaterialSlot(SectionKey key) {
        materialSlots.release(key);
    }

    private void clearMaterialSlots() {
        materialSlots.clear();
        cachedBaseMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
        cachedFarFieldMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
        cachedComposedMaterialSnapshot = RtSceneMaterialTable.Snapshot.empty();
    }

    private RtSceneMaterialTable.Snapshot snapshotBaseMaterial(int instanceLayoutHash) {
        cachedBaseMaterialSnapshot = RtSceneMaterialTable.Snapshot.fromMaterialSlotsIncremental(
                cachedBaseMaterialSnapshot,
                materialSlots,
                materialRevision,
                instanceLayoutHash
        );
        return cachedBaseMaterialSnapshot;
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
            removeSection(key);
        }
    }

    private void removeSection(SectionKey key) {
        RtAccelerationStructure removed = sections.get(key);
        if (removed != null) {
            retireSectionBlas(key, geometryRevision + 1L, removed);
            sections.remove(key);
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
        sectionGeometryGenerations.remove(key);
        sectionMaterialGenerations.remove(key);
        if (sourceRemoved) {
            cachedRendererViewRevision = -1L;
        }
    }

    private void evictCachedSectionsUntilWithinBudget(SectionKey protectedKey) {
        while (cachedResourcesOverBudget() && sections.size() > 1) {
            Iterator<Map.Entry<SectionKey, RtAccelerationStructure>> iterator = sections.entrySet().iterator();
            if (!iterator.hasNext()) {
                return;
            }
            Map.Entry<SectionKey, RtAccelerationStructure> eldest = iterator.next();
            if (eldest.getKey().equals(protectedKey) && iterator.hasNext()) {
                eldest = iterator.next();
            }
            SectionKey evictedKey = eldest.getKey();
            RtAccelerationStructure evicted = eldest.getValue();
            retireSectionBlas(evictedKey, geometryRevision + 1L, evicted);
            iterator.remove();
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
            evictedCachedSections++;
            removedSections++;
            geometryRevision++;
            materialRevision++;
        }
    }

    private boolean cachedResourcesOverBudget() {
        return sections.size() > maxCachedSections
                || cachedBlasBytes > maxCachedBytes;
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

    static boolean retiredBlasIsReleasable(long safeAfterRevision, long protectedRevision) {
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
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            pending.invalidate(key);
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            recording.invalidate(key);
        }
        pendingBuildOwnership.invalidateAsync(key);
    }

    private void invalidatePendingAsyncBuilds() {
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            pending.invalidateAll();
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            recording.invalidateAll();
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
            sections += pending.activePreferredSectionCount(foregroundBuildSectionKeys);
        }
        for (PendingSectionBlasRecording recording : pendingAsyncRecordings) {
            sections += recording.activePreferredSectionCount(foregroundBuildSectionKeys);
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
        return pendingBuilds.hasPreferred(foregroundBuildSectionKeys);
    }

    private boolean asyncBuildCapacityAvailable(boolean foregroundPending) {
        int buildBatchLimit = foregroundPending
                ? maxAsyncBuildsInFlight
                : Math.max(1, maxAsyncBuildsInFlight - FOREGROUND_ASYNC_BUILD_RESERVE_BATCHES);
        int sectionLimit = foregroundPending
                ? maxAsyncBuildSectionsInFlight
                : reservedCapacityLimit(maxAsyncBuildSectionsInFlight, FOREGROUND_ASYNC_BUILD_RESERVE_SECTIONS);
        long byteLimit = foregroundPending
                ? maxAsyncBuildBytesInFlight
                : reservedCapacityLimit(maxAsyncBuildBytesInFlight, FOREGROUND_ASYNC_BUILD_RESERVE_BYTES);
        return pendingAsyncBuilds.size() + pendingAsyncRecordings.size() < buildBatchLimit
                && pendingAsyncRetainedSectionCount() < sectionLimit
                && pendingAsyncRetainedBuildBytes() < byteLimit;
    }

    private static int reservedCapacityLimit(int capacity, int reserve) {
        if (capacity <= 0 || reserve < 0) {
            throw new IllegalArgumentException("capacity must be positive and reserve must not be negative");
        }
        return Math.max(1, capacity - Math.min(reserve, capacity - 1));
    }

    private static long reservedCapacityLimit(long capacity, long reserve) {
        if (capacity <= 0L || reserve < 0L) {
            throw new IllegalArgumentException("capacity must be positive and reserve must not be negative");
        }
        return Math.max(1L, capacity - Math.min(reserve, capacity - 1L));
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

    static final class AdaptiveBuildBudget {
        private final int maxBuilds;
        private final long maxTriangles;
        private final int minBuilds;
        private final long minTriangles;
        private final long targetNanos;
        private final long highNanos;
        private final int baselineBuilds;
        private final long baselineTriangles;
        private final int rampBuilds;
        private final long rampTriangles;
        private int currentBuilds;
        private long currentTriangles;

        AdaptiveBuildBudget(
                int maxBuilds,
                long maxTriangles,
                int minBuilds,
                long minTriangles,
                long targetNanos,
                long highNanos
        ) {
            if (maxBuilds <= 0) {
                throw new IllegalArgumentException("maxBuilds must be positive");
            }
            if (maxTriangles <= 0L) {
                throw new IllegalArgumentException("maxTriangles must be positive");
            }
            if (minBuilds <= 0 || minBuilds > maxBuilds) {
                throw new IllegalArgumentException("minBuilds must be in range 1..maxBuilds");
            }
            if (minTriangles <= 0L || minTriangles > maxTriangles) {
                throw new IllegalArgumentException("minTriangles must be in range 1..maxTriangles");
            }
            if (targetNanos <= 0L) {
                throw new IllegalArgumentException("targetNanos must be positive");
            }
            if (highNanos < targetNanos) {
                throw new IllegalArgumentException("highNanos must be greater than or equal to targetNanos");
            }
            this.maxBuilds = maxBuilds;
            this.maxTriangles = maxTriangles;
            this.minBuilds = minBuilds;
            this.minTriangles = minTriangles;
            this.targetNanos = targetNanos;
            this.highNanos = highNanos;
            this.baselineBuilds = maxBuilds;
            this.baselineTriangles = maxTriangles;
            this.rampBuilds = Math.max(
                    minBuilds,
                    Math.min(MAX_WARMUP_BUILDS, Math.max(MIN_WARMUP_BUILDS, maxBuilds / WARMUP_BUILD_DIVISOR))
            );
            this.rampTriangles = Math.max(
                    minTriangles,
                    Math.min(
                            MAX_WARMUP_TRIANGLES,
                            Math.max(1L, maxTriangles / WARMUP_TRIANGLE_DIVISOR)
                    )
            );
            this.currentBuilds = rampBuilds;
            this.currentTriangles = rampTriangles;
        }

        Limits currentLimits() {
            return new Limits(currentBuilds, currentTriangles);
        }

        void recordBuild(long elapsedNanos, boolean hasBacklog) {
            if (elapsedNanos < 0L) {
                throw new IllegalArgumentException("elapsedNanos must not be negative");
            }
            if (elapsedNanos > highNanos) {
                currentBuilds = Math.max(minBuilds, Math.max(1, currentBuilds / 2));
                currentTriangles = Math.max(minTriangles, Math.max(1L, currentTriangles / 2L));
                return;
            }
            if (hasBacklog && elapsedNanos < targetNanos) {
                currentBuilds = Math.min(maxBuilds, currentBuilds + rampBuilds);
                currentTriangles = Math.min(maxTriangles, currentTriangles + rampTriangles);
            }
        }

        void recordIdle(boolean hasBacklog) {
            if (!hasBacklog) {
                currentBuilds = rampBuilds;
                currentTriangles = rampTriangles;
            }
        }

        record Limits(int maxBuilds, long maxTriangles) {
            Limits {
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
        private final Map<SectionKey, PendingSection> sections = new LinkedHashMap<>();
        private long retainedEstimatedBytes;
        private long activeTriangleCount;
        private long activeEstimatedBytes;
        private List<RtAccelerationStructure.SectionBlasBuildResult> completedResults = List.of();
        private int nextCompletedResultIndex;
        private boolean closed;

        private PendingSectionBlasBuild(
                RtAccelerationStructure.SectionBlasBuildSubmission submission,
                List<SectionTriangleMesh> meshes
        ) {
            this.submission = Objects.requireNonNull(submission, "submission");
            Objects.requireNonNull(meshes, "meshes");
            for (SectionTriangleMesh mesh : meshes) {
                Objects.requireNonNull(mesh, "mesh");
                PendingSection previous = sections.put(
                        mesh.key(),
                        new PendingSection(mesh, true)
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

        private void invalidate(SectionKey key) {
            PendingSection section = sections.get(Objects.requireNonNull(key, "key"));
            if (section == null || !section.active()) {
                return;
            }
            sections.put(key, new PendingSection(section.mesh(), false));
            activeTriangleCount -= section.triangleCount();
            activeEstimatedBytes -= section.estimatedBytes();
        }

        private void invalidateAll() {
            if (activeTriangleCount == 0L) {
                return;
            }
            for (Map.Entry<SectionKey, PendingSection> entry : sections.entrySet()) {
                PendingSection section = entry.getValue();
                if (section.active()) {
                    entry.setValue(new PendingSection(section.mesh(), false));
                }
            }
            activeTriangleCount = 0L;
            activeEstimatedBytes = 0L;
        }

        private boolean resultWasInvalidated(SectionKey key) {
            PendingSection section = sections.get(Objects.requireNonNull(key, "key"));
            return section == null || !section.active();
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

        private record PendingSection(SectionTriangleMesh mesh, boolean active) {
            private PendingSection {
                mesh = Objects.requireNonNull(mesh, "mesh");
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
        }
    }

    private static final class PendingSectionBlasRecording implements AutoCloseable {
        private final List<SectionTriangleMesh> meshes;
        private final Set<SectionKey> invalidatedKeys = new HashSet<>();
        private Future<SubmittedSectionBlasBuild> future;
        private boolean invalidatedAll;
        private boolean closed;

        private PendingSectionBlasRecording(List<SectionTriangleMesh> meshes) {
            this.meshes = List.copyOf(Objects.requireNonNull(meshes, "meshes"));
            if (this.meshes.isEmpty()) {
                throw new IllegalArgumentException("pending async BLAS recording must contain sections");
            }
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

        private void invalidate(SectionKey key) {
            invalidatedKeys.add(Objects.requireNonNull(key, "key"));
        }

        private void invalidateAll() {
            invalidatedAll = true;
            invalidatedKeys.clear();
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
            submitted.submission().close();
        }
    }

    private record SubmittedSectionBlasBuild(
            RtAccelerationStructure.SectionBlasBuildSubmission submission,
            long submitElapsedNanos
    ) {
        private SubmittedSectionBlasBuild {
            submission = Objects.requireNonNull(submission, "submission");
            if (submitElapsedNanos < 0L) {
                throw new IllegalArgumentException("async BLAS submit elapsed time must not be negative");
            }
        }
    }

    static final class PendingBuildQueue {
        private final LinkedHashMap<SectionKey, SectionTriangleMesh> meshes = new LinkedHashMap<>();
        private final int initialSectionCapacity;
        private final long maxBytes;
        private int sectionCapacity;
        private long pendingTriangles;
        private long pendingBytes;
        private long enqueuedSections;
        private long replacedSections;
        private long cancelledSections;
        private long evictedSections;

        PendingBuildQueue() {
            this(Integer.MAX_VALUE, Long.MAX_VALUE);
        }

        PendingBuildQueue(int maxSections, long maxBytes) {
            if (maxSections <= 0) {
                throw new IllegalArgumentException("maxSections must be positive");
            }
            if (maxBytes <= 0L) {
                throw new IllegalArgumentException("maxBytes must be positive");
            }
            this.initialSectionCapacity = maxSections;
            this.sectionCapacity = maxSections;
            this.maxBytes = maxBytes;
        }

        void ensureSectionCapacity(int requiredSections) {
            if (requiredSections < 0) {
                throw new IllegalArgumentException("requiredSections must not be negative");
            }
            if (requiredSections <= sectionCapacity) {
                return;
            }
            sectionCapacity = nextPowerOfTwoSaturated(requiredSections);
        }

        int sectionCapacity() {
            return sectionCapacity;
        }

        int initialSectionCapacity() {
            return initialSectionCapacity;
        }

        void enqueue(SectionTriangleMesh mesh) {
            Objects.requireNonNull(mesh, "mesh");
            if (mesh.triangleCount() <= 0) {
                throw new IllegalArgumentException("pending BLAS build mesh must contain triangles");
            }
            SectionTriangleMesh previous = meshes.put(mesh.key(), mesh);
            enqueuedSections++;
            pendingTriangles += mesh.triangleCount();
            pendingBytes += mesh.estimatedBytes();
            if (previous != null) {
                replacedSections++;
                pendingTriangles -= previous.triangleCount();
                pendingBytes -= previous.estimatedBytes();
            }
            evictOldestUntilWithinBudget(mesh.key());
        }

        boolean owns(SectionTriangleMesh mesh) {
            Objects.requireNonNull(mesh, "mesh");
            return meshes.get(mesh.key()) == mesh;
        }

        boolean contains(SectionKey key) {
            return meshes.containsKey(Objects.requireNonNull(key, "key"));
        }

        SectionTriangleMesh pollNext(
                int builtInPass,
                long trianglesInPass,
                int maxBuildsPerFrame,
                long maxTrianglesPerFrame
        ) {
            return pollNext(
                    builtInPass,
                    trianglesInPass,
                    maxBuildsPerFrame,
                    maxTrianglesPerFrame,
                    0L,
                    Long.MAX_VALUE,
                    Set.of()
            );
        }

        SectionTriangleMesh pollNext(
                int builtInPass,
                long trianglesInPass,
                int maxBuildsPerFrame,
                long maxTrianglesPerFrame,
                long bytesInPass,
                long maxBytesPerBatch
        ) {
            return pollNext(
                    builtInPass,
                    trianglesInPass,
                    maxBuildsPerFrame,
                    maxTrianglesPerFrame,
                    bytesInPass,
                    maxBytesPerBatch,
                    Set.of()
            );
        }

        SectionTriangleMesh pollNext(
                int builtInPass,
                long trianglesInPass,
                int maxBuildsPerFrame,
                long maxTrianglesPerFrame,
                long bytesInPass,
                long maxBytesPerBatch,
                Set<SectionKey> preferredSectionKeys
        ) {
            if (builtInPass >= maxBuildsPerFrame || meshes.isEmpty()) {
                return null;
            }
            if (bytesInPass < 0L || maxBytesPerBatch <= 0L) {
                throw new IllegalArgumentException("pending BLAS byte budget must be positive");
            }
            Objects.requireNonNull(preferredSectionKeys, "preferredSectionKeys");

            SectionTriangleMesh mesh = preferredMesh(preferredSectionKeys);
            if (mesh == null) {
                mesh = meshes.entrySet().iterator().next().getValue();
            }
            if (builtInPass > 0 && trianglesInPass + mesh.triangleCount() > maxTrianglesPerFrame) {
                return null;
            }
            if (builtInPass > 0 && bytesInPass + mesh.estimatedBytes() > maxBytesPerBatch) {
                return null;
            }

            meshes.remove(mesh.key());
            pendingTriangles -= mesh.triangleCount();
            pendingBytes -= mesh.estimatedBytes();
            return mesh;
        }

        boolean hasPreferred(Set<SectionKey> preferredSectionKeys) {
            return preferredCount(preferredSectionKeys) > 0;
        }

        int preferredCount(Set<SectionKey> preferredSectionKeys) {
            Objects.requireNonNull(preferredSectionKeys, "preferredSectionKeys");
            int preferred = 0;
            for (SectionKey key : preferredSectionKeys) {
                if (meshes.containsKey(key)) {
                    preferred++;
                }
            }
            return preferred;
        }

        private SectionTriangleMesh preferredMesh(Set<SectionKey> preferredSectionKeys) {
            for (SectionKey key : preferredSectionKeys) {
                SectionTriangleMesh mesh = meshes.get(key);
                if (mesh != null) {
                    return mesh;
                }
            }
            return null;
        }

        boolean cancel(SectionKey key) {
            Objects.requireNonNull(key, "key");
            SectionTriangleMesh removed = meshes.remove(key);
            if (removed == null) {
                return false;
            }
            cancelledSections++;
            pendingTriangles -= removed.triangleCount();
            pendingBytes -= removed.estimatedBytes();
            return true;
        }

        void clear() {
            if (!meshes.isEmpty()) {
                cancelledSections += meshes.size();
            }
            meshes.clear();
            pendingTriangles = 0L;
            pendingBytes = 0L;
        }

        boolean isEmpty() {
            return meshes.isEmpty();
        }

        int size() {
            return meshes.size();
        }

        long pendingTriangles() {
            return pendingTriangles;
        }

        long pendingBytes() {
            return pendingBytes;
        }

        long enqueuedSections() {
            return enqueuedSections;
        }

        long replacedSections() {
            return replacedSections;
        }

        long cancelledSections() {
            return cancelledSections;
        }

        long evictedSections() {
            return evictedSections;
        }

        private void evictOldestUntilWithinBudget(SectionKey newestKey) {
            while ((meshes.size() > sectionCapacity || pendingBytes > maxBytes) && meshes.size() > 1) {
                Iterator<Map.Entry<SectionKey, SectionTriangleMesh>> iterator = meshes.entrySet().iterator();
                if (!iterator.hasNext()) {
                    return;
                }
                Map.Entry<SectionKey, SectionTriangleMesh> eldest = iterator.next();
                if (eldest.getKey().equals(newestKey) && iterator.hasNext()) {
                    eldest = iterator.next();
                }
                SectionTriangleMesh evicted = eldest.getValue();
                iterator.remove();
                pendingTriangles -= evicted.triangleCount();
                pendingBytes -= evicted.estimatedBytes();
                evictedSections++;
            }
        }

        private static int nextPowerOfTwoSaturated(int value) {
            if (value <= 1) {
                return 1;
            }
            if (value > 1 << 30) {
                return Integer.MAX_VALUE;
            }
            return 1 << (32 - Integer.numberOfLeadingZeros(value - 1));
        }
    }

    static final class PendingBuildOwnership {
        private final Map<SectionKey, SectionTriangleMesh> asyncOwners = new HashMap<>();

        boolean enqueueIfUnowned(SectionTriangleMesh mesh, PendingBuildQueue queue) {
            Objects.requireNonNull(mesh, "mesh");
            Objects.requireNonNull(queue, "queue");
            if (queue.owns(mesh) || asyncOwners.get(mesh.key()) == mesh) {
                return false;
            }
            queue.enqueue(mesh);
            return true;
        }

        boolean ownsSection(SectionKey key, PendingBuildQueue queue) {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(queue, "queue");
            return queue.contains(key) || asyncOwners.containsKey(key);
        }

        List<SectionTriangleMesh> claimAsync(List<SectionTriangleMesh> meshes) {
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

        void invalidateAsync(SectionKey key) {
            asyncOwners.remove(Objects.requireNonNull(key, "key"));
        }

        void releaseAsync(SectionTriangleMesh mesh) {
            Objects.requireNonNull(mesh, "mesh");
            asyncOwners.remove(mesh.key(), mesh);
        }

        void releaseAsync(Collection<SectionTriangleMesh> meshes) {
            Objects.requireNonNull(meshes, "meshes");
            for (SectionTriangleMesh mesh : meshes) {
                releaseAsync(mesh);
            }
        }

        void clearAsync() {
            asyncOwners.clear();
        }
    }

    record TlasBuildInput(
            long revision,
            long resourceRevision,
            RendererViewState viewState,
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
        TlasBuildInput(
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
                    RendererViewState.allResident(),
                    sectionKeys,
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

        TlasBuildInput(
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
                    RendererViewState.allResident(),
                    sectionKeys,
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

        TlasBuildInput {
            viewState = Objects.requireNonNull(viewState, "viewState");
            sectionKeys = List.copyOf(sectionKeys);
            instances = List.copyOf(instances);
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            if (revision < 0L || resourceRevision < 0L) {
                throw new IllegalArgumentException("scene and resource revisions must not be negative");
            }
            if (new java.util.HashSet<>(sectionKeys).size() != sectionKeys.size()) {
                throw new IllegalArgumentException("section coverage keys must not contain duplicates");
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

        boolean hasPendingSectionBuilds() {
            return pendingSectionBuilds > 0;
        }
    }

    record TlasBuildStats(
            long revision,
            long resourceRevision,
            long materialRevision,
            int instances,
            int pendingSectionBuilds,
            long pendingTriangles,
            long cachedTriangles
    ) {
        TlasBuildStats {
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

        boolean hasPendingSectionBuilds() {
            return pendingSectionBuilds > 0;
        }
    }

    private record ActiveViewSnapshot(
            List<Map.Entry<SectionKey, RtAccelerationStructure>> baseEntries,
            List<RtFarFieldBlasCache.ActiveCell> farFieldCells,
            List<SectionKey> coveredSectionKeys,
            int uncoveredSections
    ) {
        private ActiveViewSnapshot {
            baseEntries = List.copyOf(baseEntries);
            farFieldCells = List.copyOf(farFieldCells);
            coveredSectionKeys = List.copyOf(coveredSectionKeys);
            if (new java.util.HashSet<>(coveredSectionKeys).size() != coveredSectionKeys.size()) {
                throw new IllegalArgumentException("active Base/FarField coverage must not overlap");
            }
            if (uncoveredSections < 0) {
                throw new IllegalArgumentException("active view uncovered section count must not be negative");
            }
        }

        private static ActiveViewSnapshot empty() {
            return new ActiveViewSnapshot(List.of(), List.of(), List.of(), 0);
        }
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
