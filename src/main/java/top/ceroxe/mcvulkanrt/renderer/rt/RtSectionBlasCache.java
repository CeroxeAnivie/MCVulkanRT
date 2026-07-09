package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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
    private static final int DEFAULT_MAX_BUILDS_PER_FRAME = 32;
    private static final long DEFAULT_MAX_TRIANGLES_PER_FRAME = 768_000L;
    private static final int DEFAULT_MAX_ASYNC_BUILDS_IN_FLIGHT = 8;
    private static final int DEFAULT_MAX_ASYNC_BUILD_SECTIONS_IN_FLIGHT = 256;
    private static final long DEFAULT_MAX_ASYNC_BUILD_BYTES_IN_FLIGHT = 512L * 1024L * 1024L;
    private static final long TARGET_BUILD_NANOS = 4_000_000L;
    private static final long HIGH_BUILD_NANOS = 8_000_000L;
    private static final int MIN_ADAPTIVE_BUILDS_PER_FRAME = 1;
    private static final long MIN_ADAPTIVE_TRIANGLES_PER_FRAME = 12_000L;
    private static final int WARMUP_BUILD_DIVISOR = 8;
    private static final int MIN_WARMUP_BUILDS = 2;
    private static final int MAX_WARMUP_BUILDS = 8;
    private static final long WARMUP_TRIANGLE_DIVISOR = 8L;
    private static final long MAX_WARMUP_TRIANGLES = 192_000L;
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
    private final AdaptiveBuildBudget adaptiveBuildBudget;
    private final PendingBuildQueue pendingBuilds;
    private final Map<SectionKey, RtAccelerationStructure> sections = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<SectionKey, Integer> sectionTriangleCounts = new HashMap<>();
    private final Map<SectionKey, Long> sectionBlasStorageBytes = new HashMap<>();
    private final Map<SectionKey, RtSceneMaterialTable.SectionMaterial> sectionMaterials = new HashMap<>();
    private final Map<SectionKey, Integer> sectionMaterialSlots = new HashMap<>();
    private final List<RtSceneMaterialTable.SectionMaterial> materialSlotContents = new ArrayList<>();
    private final List<Integer> materialSlotFirstFaces = new ArrayList<>();
    private final List<Integer> materialSlotFaceCapacities = new ArrayList<>();
    private final List<RetiredSectionBlas> retiredSectionBlases = new ArrayList<>();
    private final List<PendingSectionBlasBuild> pendingAsyncBuilds = new ArrayList<>();
    private long appliedBatches;
    private long buildPasses;
    private long budgetLimitedPasses;
    private long asyncBuildSubmissions;
    private long asyncBuildCompletions;
    private long asyncBuildPollsNotReady;
    private long asyncBuildResultDiscards;
    private long asyncBuildCloseWaits;
    private long asyncBuildBlockedPasses;
    private long builtSections;
    private long removedSections;
    private long emptyMeshes;
    private long fullResyncClears;
    private long cachedTriangles;
    private long cachedBlasBytes;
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
    private int materialFaceCapacity;
    private long revision;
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
    }

    synchronized void enqueue(
            Collection<SectionTriangleMesh> builtMeshes,
            Set<SectionKey> removedSectionKeys,
            boolean fullResyncRequested
    ) {
        Objects.requireNonNull(builtMeshes, "builtMeshes");
        Objects.requireNonNull(removedSectionKeys, "removedSectionKeys");
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }

        if (fullResyncRequested) {
            invalidatePendingAsyncBuilds();
            pendingBuilds.clear();
            retireAllSections(revision + 1L);
            sections.clear();
            sectionTriangleCounts.clear();
            sectionBlasStorageBytes.clear();
            sectionMaterials.clear();
            clearMaterialSlots();
            cachedTriangles = 0L;
            cachedBlasBytes = 0L;
            fullResyncClears++;
            revision++;
        } else {
            removeSections(removedSectionKeys);
        }

        for (SectionTriangleMesh mesh : builtMeshes) {
            enqueueOrRemoveEmptyMesh(mesh);
        }

        if (fullResyncRequested || !builtMeshes.isEmpty() || !removedSectionKeys.isEmpty()) {
            appliedBatches++;
        }
    }

    synchronized void processFrameBudget() {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }

        pollPendingAsyncBuilds();

        AdaptiveBuildBudget.Limits limits = adaptiveBuildBudget.currentLimits();
        int submittedInPass = 0;
        long trianglesSubmittedInPass = 0L;
        while (!pendingBuilds.isEmpty()
                && asyncBuildCapacityAvailable()
                && submittedInPass < limits.maxBuilds()) {
            List<SectionTriangleMesh> buildBatch = drainBuildBatch(limits, submittedInPass, trianglesSubmittedInPass);
            if (buildBatch.isEmpty()) {
                break;
            }
            submitAsyncBuildBatch(buildBatch);
            submittedInPass += buildBatch.size();
            for (SectionTriangleMesh mesh : buildBatch) {
                trianglesSubmittedInPass += mesh.triangleCount();
            }
        }
        if (submittedInPass == 0 && pendingAsyncBuilds.isEmpty()) {
            adaptiveBuildBudget.recordIdle(hasAnyPendingSectionBuilds());
        }

        if (submittedInPass > 0) {
            buildPasses++;
        }
        if (!pendingBuilds.isEmpty() && !asyncBuildCapacityAvailable()) {
            asyncBuildBlockedPasses++;
        }
        if (!pendingBuilds.isEmpty()) {
            budgetLimitedPasses++;
        }
    }

    synchronized String summary(String name) {
        return name
                + "{cachedSections=" + sections.size()
                + ", pendingSections=" + pendingBuilds.size()
                + ", pendingAsyncBuildBatches=" + pendingAsyncBuilds.size()
                + ", pendingAsyncBuildSections=" + pendingAsyncSectionBuildCount()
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
                + ", builtSections=" + builtSections
                + ", removedSections=" + removedSections
                + ", emptyMeshes=" + emptyMeshes
                + ", cachedTriangles=" + cachedTriangles
                + ", cachedBlasBytes=" + cachedBlasBytes
                + ", materialSlots=" + materialSlotContents.size()
                + ", materialFaceCapacity=" + materialFaceCapacity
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
                + ", revision=" + revision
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
                + ", maxPendingSections=" + maxPendingSections
                + ", maxPendingBytes=" + maxPendingBytes
                + ", maxCachedSections=" + maxCachedSections
                + ", maxCachedBytes=" + maxCachedBytes
                + ", fullResyncClears=" + fullResyncClears
                + "}";
    }

    synchronized void releaseRetiredBlasesThrough(long protectedRevision) {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }
        closeRetiredBlasesThrough(protectedRevision);
    }

    synchronized TlasBuildInput snapshotTlasBuildInput() {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }

        List<Map.Entry<SectionKey, RtAccelerationStructure>> entries = new ArrayList<>(sections.entrySet());
        entries.sort(Comparator
                .comparingInt((Map.Entry<SectionKey, RtAccelerationStructure> entry) -> entry.getKey().x())
                .thenComparingInt(entry -> entry.getKey().y())
                .thenComparingInt(entry -> entry.getKey().z()));

        List<RtAccelerationStructure.TlasInstance> instances = new ArrayList<>(entries.size());
        for (Map.Entry<SectionKey, RtAccelerationStructure> entry : entries) {
            Integer materialSlot = sectionMaterialSlots.get(entry.getKey());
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
        }

        return new TlasBuildInput(
                revision,
                instances,
                RtSceneMaterialTable.Snapshot.fromMaterialSlots(
                        materialSlotContents,
                        materialSlotFirstFacesArray(),
                        materialFaceCapacity,
                        revision,
                        sectionInstanceLayoutHash(entries)
                ),
                pendingSectionBuildCount(),
                pendingSectionBuildTriangles(),
                cachedTriangles
        );
    }

    private int sectionInstanceLayoutHash(List<Map.Entry<SectionKey, RtAccelerationStructure>> entries) {
        int result = 1;
        for (int index = 0; index < entries.size(); index++) {
            SectionKey key = entries.get(index).getKey();
            Integer materialSlot = sectionMaterialSlots.get(key);
            if (materialSlot == null) {
                throw new IllegalStateException("missing RT section material slot for " + key);
            }
            result = 31 * result + index;
            result = 31 * result + materialSlot;
            result = 31 * result + key.x();
            result = 31 * result + key.y();
            result = 31 * result + key.z();
        }
        return result;
    }

    private int[] materialSlotFirstFacesArray() {
        int[] firstFaces = new int[materialSlotFirstFaces.size()];
        for (int index = 0; index < materialSlotFirstFaces.size(); index++) {
            firstFaces[index] = materialSlotFirstFaces.get(index);
        }
        return firstFaces;
    }

    synchronized TlasBuildStats snapshotTlasBuildStats() {
        if (closed) {
            throw new IllegalStateException("RT section BLAS cache is already closed");
        }

        return new TlasBuildStats(
                revision,
                sections.size(),
                pendingSectionBuildCount(),
                pendingSectionBuildTriangles(),
                cachedTriangles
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
        failure = closeAllSectionsCollecting(failure);
        failure = closeAllRetiredSectionBlasesCollecting(failure);
        try {
            sections.clear();
            sectionTriangleCounts.clear();
            sectionBlasStorageBytes.clear();
            sectionMaterials.clear();
            clearMaterialSlots();
            cachedTriangles = 0L;
            cachedBlasBytes = 0L;
            retiredSectionBlasBytes = 0L;
        } finally {
            if (failure != null) {
                throw failure;
            }
        }
    }

    private void enqueueOrRemoveEmptyMesh(SectionTriangleMesh mesh) {
        Objects.requireNonNull(mesh, "mesh");
        invalidatePendingAsyncBuild(mesh.key());
        if (mesh.triangleCount() == 0) {
            emptyMeshes++;
            pendingBuilds.cancel(mesh.key());
            removeSection(mesh.key());
            return;
        }
        pendingBuilds.enqueue(mesh);
    }

    private void submitAsyncBuildBatch(List<SectionTriangleMesh> meshes) {
        long submitStart = System.nanoTime();
        RtAccelerationStructure.SectionBlasBuildSubmission submission =
                RtAccelerationStructure.submitSectionBlasBatchAsync(
                        device,
                        allocator,
                        commandContext,
                        scratchAlignmentBytes,
                        meshes
                );
        pendingAsyncBuilds.add(new PendingSectionBlasBuild(submission, meshes));
        long submitElapsedNanos = System.nanoTime() - submitStart;
        recordBuildBatchTelemetry(meshes, submitElapsedNanos);
        adaptiveBuildBudget.recordBuild(submitElapsedNanos, hasAnyPendingSectionBuilds());
        asyncBuildSubmissions++;
    }

    private void pollPendingAsyncBuilds() {
        Iterator<PendingSectionBlasBuild> iterator = pendingAsyncBuilds.iterator();
        while (iterator.hasNext()) {
            PendingSectionBlasBuild pending = iterator.next();
            RtAccelerationStructure.CompletedSectionBlasBuild completed = pending.submission().completeIfReady();
            if (completed == null) {
                asyncBuildPollsNotReady++;
                break;
            }

            iterator.remove();
            applyCompletedAsyncBuild(pending, completed);
            recordAsyncBuildLatencyTelemetry(completed.elapsedNanos());
            asyncBuildCompletions++;
        }
    }

    private List<SectionTriangleMesh> drainBuildBatch(
            AdaptiveBuildBudget.Limits limits,
            int submittedInPass,
            long trianglesSubmittedInPass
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
                    remainingBytes
            );
            if (mesh == null) {
                break;
            }
            buildBatch.add(mesh);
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

    private void applyCompletedAsyncBuild(
            PendingSectionBlasBuild pending,
            RtAccelerationStructure.CompletedSectionBlasBuild completed
    ) {
        int appliedResults = 0;
        try {
            for (RtAccelerationStructure.SectionBlasBuildResult result : completed.results()) {
                if (pending.resultWasInvalidated(result.mesh().key())) {
                    result.blas().close();
                    asyncBuildResultDiscards++;
                    appliedResults++;
                    continue;
                }
                replaceSectionBlas(result.mesh(), result.blas());
                appliedResults++;
            }
        } catch (RuntimeException ex) {
            closeUnappliedResultsSuppressing(ex, completed.results(), appliedResults);
            throw ex;
        }
    }

    private void replaceSectionBlas(SectionTriangleMesh mesh, RtAccelerationStructure blas) {
        SectionKey key = mesh.key();
        RtAccelerationStructure previous = sections.get(key);
        Integer previousTriangles = sectionTriangleCounts.get(key);
        Long previousStorageBytes = sectionBlasStorageBytes.get(key);
        if (previous != null) {
            retireSectionBlas(revision + 1L, previous);
        }

        sections.put(key, blas);
        sectionTriangleCounts.put(key, mesh.triangleCount());
        sectionBlasStorageBytes.put(key, blas.storageBytes());
        RtSceneMaterialTable.SectionMaterial material = RtSceneMaterialTable.SectionMaterial.fromMesh(mesh);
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
        revision++;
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
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(material, "material");
        int slot = materialSlot(key);
        int requiredFaces = material.faceCount();
        int currentCapacity = materialSlotFaceCapacities.get(slot);
        if (requiredFaces > currentCapacity) {
            materialSlotFirstFaces.set(slot, materialFaceCapacity);
            materialSlotFaceCapacities.set(slot, requiredFaces);
            materialFaceCapacity = checkedIntAdd(materialFaceCapacity, requiredFaces);
        }
        materialSlotContents.set(slot, material);
    }

    private int materialSlot(SectionKey key) {
        Integer existingSlot = sectionMaterialSlots.get(key);
        if (existingSlot != null) {
            return existingSlot;
        }
        int slot = materialSlotContents.size();
        sectionMaterialSlots.put(key, slot);
        materialSlotContents.add(RtSceneMaterialTable.tombstoneSectionMaterial());
        materialSlotFirstFaces.add(materialFaceCapacity);
        materialSlotFaceCapacities.add(1);
        materialFaceCapacity = checkedIntAdd(materialFaceCapacity, 1);
        return slot;
    }

    private void tombstoneMaterialSlot(SectionKey key) {
        Integer slot = sectionMaterialSlots.get(key);
        if (slot == null) {
            return;
        }
        materialSlotContents.set(slot, RtSceneMaterialTable.tombstoneSectionMaterial());
    }

    private void clearMaterialSlots() {
        sectionMaterialSlots.clear();
        materialSlotContents.clear();
        materialSlotFirstFaces.clear();
        materialSlotFaceCapacities.clear();
        materialFaceCapacity = 0;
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
            retireSectionBlas(revision + 1L, removed);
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
            revision++;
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
            retireSectionBlas(revision + 1L, evicted);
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
            revision++;
        }
    }

    private boolean cachedResourcesOverBudget() {
        return sections.size() > maxCachedSections || cachedBlasBytes > maxCachedBytes;
    }

    private static int checkedIntAdd(int left, int right) {
        int result = left + right;
        if (((left ^ result) & (right ^ result)) < 0) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    private void retireAllSections(long safeAfterRevision) {
        for (RtAccelerationStructure blas : sections.values()) {
            retireSectionBlas(safeAfterRevision, blas);
        }
    }

    private void retireSectionBlas(long safeAfterRevision, RtAccelerationStructure blas) {
        retiredSectionBlases.add(new RetiredSectionBlas(safeAfterRevision, blas));
        retiredSectionBlasBytes += blas.storageBytes();
        peakRetiredSectionBlasBytes = Math.max(peakRetiredSectionBlasBytes, retiredSectionBlasBytes);
    }

    private void closeRetiredBlasesThrough(long protectedRevision) {
        RuntimeException failure = null;
        Iterator<RetiredSectionBlas> iterator = retiredSectionBlases.iterator();
        while (iterator.hasNext()) {
            RetiredSectionBlas retired = iterator.next();
            if (retired.safeAfterRevision() > protectedRevision) {
                continue;
            }
            failure = closeRetiredSectionBlasCollecting(failure, retired);
            iterator.remove();
        }
        if (failure != null) {
            throw failure;
        }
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
    }

    private void invalidatePendingAsyncBuilds() {
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            pending.invalidateAll();
        }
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
        return sections;
    }

    private long pendingAsyncTriangleBuildCount() {
        long triangles = 0L;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            triangles += pending.activeTriangleCount();
        }
        return triangles;
    }

    private long pendingAsyncBuildBytes() {
        long bytes = 0L;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            bytes += pending.activeEstimatedBytes();
        }
        return bytes;
    }

    private int pendingAsyncRetainedSectionCount() {
        int sections = 0;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            sections += pending.retainedSectionCount();
        }
        return sections;
    }

    private long pendingAsyncRetainedBuildBytes() {
        long bytes = 0L;
        for (PendingSectionBlasBuild pending : pendingAsyncBuilds) {
            bytes += pending.retainedEstimatedBytes();
        }
        return bytes;
    }

    private boolean asyncBuildCapacityAvailable() {
        return pendingAsyncBuilds.size() < maxAsyncBuildsInFlight
                && pendingAsyncRetainedSectionCount() < maxAsyncBuildSectionsInFlight
                && pendingAsyncRetainedBuildBytes() < maxAsyncBuildBytesInFlight;
    }

    private RuntimeException closePendingAsyncBuildCollecting(RuntimeException failure) {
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
                        new PendingSection(mesh.triangleCount(), mesh.estimatedBytes(), true)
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

        private void invalidate(SectionKey key) {
            PendingSection section = sections.get(Objects.requireNonNull(key, "key"));
            if (section == null || !section.active()) {
                return;
            }
            sections.put(key, new PendingSection(section.triangleCount(), section.estimatedBytes(), false));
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
                    entry.setValue(new PendingSection(section.triangleCount(), section.estimatedBytes(), false));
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

        private long activeTriangleCount() {
            return activeTriangleCount;
        }

        private long activeEstimatedBytes() {
            return activeEstimatedBytes;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            submission.close();
        }

        private record PendingSection(long triangleCount, long estimatedBytes, boolean active) {
            private PendingSection {
                if (triangleCount <= 0L) {
                    throw new IllegalArgumentException("pending async BLAS section triangle count must be positive");
                }
                if (estimatedBytes <= 0L) {
                    throw new IllegalArgumentException("pending async BLAS section byte count must be positive");
                }
            }
        }
    }

    static final class PendingBuildQueue {
        private final LinkedHashMap<SectionKey, SectionTriangleMesh> meshes = new LinkedHashMap<>();
        private final int maxSections;
        private final long maxBytes;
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
            this.maxSections = maxSections;
            this.maxBytes = maxBytes;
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
                    Long.MAX_VALUE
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
            if (builtInPass >= maxBuildsPerFrame || meshes.isEmpty()) {
                return null;
            }
            if (bytesInPass < 0L || maxBytesPerBatch <= 0L) {
                throw new IllegalArgumentException("pending BLAS byte budget must be positive");
            }

            Iterator<Map.Entry<SectionKey, SectionTriangleMesh>> iterator = meshes.entrySet().iterator();
            Map.Entry<SectionKey, SectionTriangleMesh> entry = iterator.next();
            SectionTriangleMesh mesh = entry.getValue();
            if (builtInPass > 0 && trianglesInPass + mesh.triangleCount() > maxTrianglesPerFrame) {
                return null;
            }
            if (builtInPass > 0 && bytesInPass + mesh.estimatedBytes() > maxBytesPerBatch) {
                return null;
            }

            iterator.remove();
            pendingTriangles -= mesh.triangleCount();
            pendingBytes -= mesh.estimatedBytes();
            return mesh;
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
            while ((meshes.size() > maxSections || pendingBytes > maxBytes) && meshes.size() > 1) {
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
    }

    record TlasBuildInput(
            long revision,
            List<RtAccelerationStructure.TlasInstance> instances,
            RtSceneMaterialTable.Snapshot materialSnapshot,
            int pendingSectionBuilds,
            long pendingTriangles,
            long cachedTriangles
    ) {
        TlasBuildInput {
            instances = List.copyOf(instances);
            materialSnapshot = Objects.requireNonNull(materialSnapshot, "materialSnapshot");
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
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
        }

        boolean hasPendingSectionBuilds() {
            return pendingSectionBuilds > 0;
        }
    }

    record TlasBuildStats(
            long revision,
            int instances,
            int pendingSectionBuilds,
            long pendingTriangles,
            long cachedTriangles
    ) {
        TlasBuildStats {
            if (revision < 0L) {
                throw new IllegalArgumentException("revision must not be negative");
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

    private record RetiredSectionBlas(long safeAfterRevision, RtAccelerationStructure accelerationStructure) {
        private RetiredSectionBlas {
            if (safeAfterRevision < 0L) {
                throw new IllegalArgumentException("safeAfterRevision must not be negative");
            }
            accelerationStructure = Objects.requireNonNull(accelerationStructure, "accelerationStructure");
        }
    }
}
