package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.scene.AsyncSectionBuildPipeline;
import top.ceroxe.mcvulkanrt.renderer.scene.ChunkKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneCacheBudget;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionEncodedSnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometrySnapshot;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionTriangleMesh;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Renderer 后端的帧末更新入口。
 *
 * <p>当前阶段还没有 Vulkan backend，但仍然要先固定 update contract：hook 层只写入
 * scene database，帧末只消费不可变 batch。未来 BLAS/TLAS builder 只能接这个 batch，
 * 不能直接窥探 pending 集合。</p>
 */
public final class RendererUpdateLoop implements AutoCloseable {
    private static final long INITIAL_VERBOSE_BATCHES = 8;
    private static final long UPDATE_LOG_INTERVAL = 256;
    private static final int DEFAULT_MAX_SECTION_SNAPSHOTS_PER_FRAME = 48;
    private static final int DEFAULT_MAX_COMPLETED_SECTION_BUILDS_PER_FRAME = 8;
    private static final int MAX_DEFAULT_SECTION_BUILD_THREADS = 4;
    private static final int RESERVED_SYSTEM_THREADS = 2;
    private static final int MIN_SECTION_SNAPSHOTS_PER_FRAME = 4;
    private static final long TARGET_UPDATE_NANOS = 4_000_000L;
    private static final long HIGH_UPDATE_NANOS = 8_000_000L;
    private static final String MAX_SECTION_SNAPSHOTS_PER_FRAME_PROPERTY =
            "mcvulkanrt.renderer.maxSectionSnapshotsPerFrame";
    private static final String MAX_COMPLETED_SECTION_BUILDS_PER_FRAME_PROPERTY =
            "mcvulkanrt.renderer.maxCompletedSectionBuildsPerFrame";
    private static final String SECTION_BUILD_THREADS_PROPERTY =
            "mcvulkanrt.renderer.sectionBuildThreads";

    private final SceneDatabase sceneDatabase;
    private final SectionMaterialCache sectionMaterialCache;
    private final SectionGeometryCache sectionGeometryCache;
    private final SectionMeshCache sectionMeshCache;
    private final PendingSceneWork pendingSceneWork = new PendingSceneWork();
    private final AsyncSectionBuildPipeline sectionBuildPipeline;
    private final Map<SectionKey, Long> sectionBuildGenerations = new HashMap<>();
    private final int maxSectionSnapshotsPerFrame;
    private final int maxCompletedSectionBuildsPerFrame;
    private final SceneCacheBudget budget;
    private final boolean logUpdates;
    private int adaptiveSectionSnapshotsPerFrame;
    private long nextSectionBuildGeneration = 1L;
    private final AtomicLong drainedFrames = new AtomicLong();
    private final AtomicLong changedBatches = new AtomicLong();
    private final AtomicLong fullResyncBatches = new AtomicLong();
    private final AtomicLong budgetLimitedBatches = new AtomicLong();
    private final AtomicLong submittedSectionBuilds = new AtomicLong();
    private final AtomicLong completedSectionBuilds = new AtomicLong();
    private final AtomicLong staleCompletedSectionBuilds = new AtomicLong();
    private final AtomicReference<RendererFrameUpdate> lastChangedUpdate = new AtomicReference<>();
    private final AtomicReference<RendererFrameState> latestFrameState =
            new AtomicReference<>(RendererFrameState.unavailable());

    public RendererUpdateLoop(
            SceneDatabase sceneDatabase,
            SectionMaterialCache sectionMaterialCache,
            SectionGeometryCache sectionGeometryCache,
            SectionMeshCache sectionMeshCache
    ) {
        this(
                sceneDatabase,
                sectionMaterialCache,
                sectionGeometryCache,
                sectionMeshCache,
                positiveIntProperty(MAX_SECTION_SNAPSHOTS_PER_FRAME_PROPERTY, DEFAULT_MAX_SECTION_SNAPSHOTS_PER_FRAME),
                positiveIntProperty(
                        MAX_COMPLETED_SECTION_BUILDS_PER_FRAME_PROPERTY,
                        DEFAULT_MAX_COMPLETED_SECTION_BUILDS_PER_FRAME
                ),
                positiveIntProperty(SECTION_BUILD_THREADS_PROPERTY, defaultSectionBuildThreads()),
                SceneCacheBudget.DEFAULT,
                true
        );
    }

    RendererUpdateLoop(
            SceneDatabase sceneDatabase,
            SectionMaterialCache sectionMaterialCache,
            SectionGeometryCache sectionGeometryCache,
            SectionMeshCache sectionMeshCache,
            int maxSectionSnapshotsPerFrame
    ) {
        this(
                sceneDatabase,
                sectionMaterialCache,
                sectionGeometryCache,
                sectionMeshCache,
                maxSectionSnapshotsPerFrame,
                Math.max(DEFAULT_MAX_COMPLETED_SECTION_BUILDS_PER_FRAME, maxSectionSnapshotsPerFrame),
                1,
                SceneCacheBudget.DEFAULT,
                true
        );
    }

    RendererUpdateLoop(
            SceneDatabase sceneDatabase,
            SectionMaterialCache sectionMaterialCache,
            SectionGeometryCache sectionGeometryCache,
            SectionMeshCache sectionMeshCache,
            int maxSectionSnapshotsPerFrame,
            boolean logUpdates
    ) {
        this(
                sceneDatabase,
                sectionMaterialCache,
                sectionGeometryCache,
                sectionMeshCache,
                maxSectionSnapshotsPerFrame,
                Math.max(DEFAULT_MAX_COMPLETED_SECTION_BUILDS_PER_FRAME, maxSectionSnapshotsPerFrame),
                1,
                SceneCacheBudget.DEFAULT,
                logUpdates
        );
    }

    RendererUpdateLoop(
            SceneDatabase sceneDatabase,
            SectionMaterialCache sectionMaterialCache,
            SectionGeometryCache sectionGeometryCache,
            SectionMeshCache sectionMeshCache,
            int maxSectionSnapshotsPerFrame,
            int maxCompletedSectionBuildsPerFrame,
            int sectionBuildThreads,
            boolean logUpdates
    ) {
        this(
                sceneDatabase,
                sectionMaterialCache,
                sectionGeometryCache,
                sectionMeshCache,
                maxSectionSnapshotsPerFrame,
                maxCompletedSectionBuildsPerFrame,
                sectionBuildThreads,
                SceneCacheBudget.DEFAULT,
                logUpdates
        );
    }

    RendererUpdateLoop(
            SceneDatabase sceneDatabase,
            SectionMaterialCache sectionMaterialCache,
            SectionGeometryCache sectionGeometryCache,
            SectionMeshCache sectionMeshCache,
            int maxSectionSnapshotsPerFrame,
            int maxCompletedSectionBuildsPerFrame,
            int sectionBuildThreads,
            SceneCacheBudget budget,
            boolean logUpdates
    ) {
        this.sceneDatabase = Objects.requireNonNull(sceneDatabase, "sceneDatabase");
        this.sectionMaterialCache = Objects.requireNonNull(sectionMaterialCache, "sectionMaterialCache");
        this.sectionGeometryCache = Objects.requireNonNull(sectionGeometryCache, "sectionGeometryCache");
        this.sectionMeshCache = Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
        this.budget = Objects.requireNonNull(budget, "budget");
        if (maxSectionSnapshotsPerFrame <= 0) {
            throw new IllegalArgumentException("maxSectionSnapshotsPerFrame must be positive");
        }
        if (maxCompletedSectionBuildsPerFrame <= 0) {
            throw new IllegalArgumentException("maxCompletedSectionBuildsPerFrame must be positive");
        }
        if (sectionBuildThreads <= 0) {
            throw new IllegalArgumentException("sectionBuildThreads must be positive");
        }
        this.maxSectionSnapshotsPerFrame = maxSectionSnapshotsPerFrame;
        this.maxCompletedSectionBuildsPerFrame = maxCompletedSectionBuildsPerFrame;
        this.logUpdates = logUpdates;
        this.adaptiveSectionSnapshotsPerFrame = maxSectionSnapshotsPerFrame;
        this.sectionBuildPipeline = new AsyncSectionBuildPipeline(sectionBuildThreads);
    }

    public RendererFrameUpdate drainFrameUpdates() {
        drainedFrames.incrementAndGet();
        RendererFrameState frameState = latestFrameState.get();
        pendingSceneWork.ingest(sceneDatabase.drainPendingUpdates());
        int completedDrainBudgetThisFrame = completedBuildDrainBudgetThisFrame();
        int sectionBudgetThisFrame = sectionSubmissionBudgetThisFrame(completedDrainBudgetThisFrame);
        SceneUpdateBatch submissionBatch = pendingSceneWork.drainFrame(sectionBudgetThisFrame);
        invalidateStaleBuilds(submissionBatch);
        CompletedBuildBatch completedBuildBatch = drainCompletedBuilds(completedDrainBudgetThisFrame);
        SceneUpdateBatch batch = buildFrameBatch(submissionBatch, completedBuildBatch);
        int submittedBuilds = submitSectionBuilds(submissionBatch);
        boolean stillPending = pendingSceneWork.hasPendingWork() || sectionBuildPipeline.hasPendingWork();
        if (!batch.hasChanges()) {
            if (stillPending) {
                budgetLimitedBatches.incrementAndGet();
            }
            return RendererFrameUpdate.empty(batch, frameState);
        }

        long updateStartNanos = System.nanoTime();
        SectionMaterialCache.ApplyResult cacheResult = sectionMaterialCache.applyPrepared(
                batch,
                completedBuildBatch.encodedSections()
        );
        SectionGeometryCache.ApplyResult geometryResult = sectionGeometryCache.applyPrepared(
                completedBuildBatch.geometrySections(),
                batch.removedSections(),
                batch.fullResyncRequested()
        );
        SectionMeshCache.ApplyResult meshResult = sectionMeshCache.applyPrepared(
                completedBuildBatch.meshes(),
                batch.removedSections(),
                batch.fullResyncRequested()
        );
        long updateNanos = System.nanoTime() - updateStartNanos;
        adjustSectionBudget(updateNanos, meshResult.builtInBatch() + submittedBuilds);

        RendererFrameUpdate update = new RendererFrameUpdate(batch, cacheResult, geometryResult, meshResult, frameState);
        lastChangedUpdate.set(update);
        long changed = changedBatches.incrementAndGet();
        if (batch.fullResyncRequested()) {
            fullResyncBatches.incrementAndGet();
        }
        if (stillPending) {
            budgetLimitedBatches.incrementAndGet();
        }
        if (logUpdates && shouldLog(changed, UPDATE_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "renderer update batch drained count={}, {}, encodedSections={}, removedMaterialSections={}, cachedSections={}, builtGeometrySections={}, removedGeometrySections={}, facesInBatch={}, builtMeshSections={}, removedMeshSections={}, trianglesInBatch={}, updateMillis={}, submittedSectionBuilds={}, completedSectionBuilds={}, staleCompletedSectionBuilds={}, pendingSceneSections={}, pendingSceneRemovals={}, pendingCpuBuilds={}, completedCpuBuildsWaiting={}, sectionBudgetThisFrame={}, nextSectionBudget={}, maxSectionSnapshotsPerFrame={}, maxCompletedSectionBuildsPerFrame={}, budgetLimited={}",
                    changed,
                    batch.summary(),
                    cacheResult.encodedInBatch(),
                    cacheResult.removedInBatch(),
                    cacheResult.cachedSections(),
                    geometryResult.builtInBatch(),
                    geometryResult.removedInBatch(),
                    geometryResult.facesInBatch(),
                    meshResult.builtInBatch(),
                    meshResult.removedInBatch(),
                    meshResult.trianglesInBatch(),
                    updateNanos / 1_000_000L,
                    submittedBuilds,
                    completedBuildBatch.size(),
                    completedBuildBatch.staleResults(),
                    pendingSceneWork.pendingSectionSnapshots(),
                    pendingSceneWork.pendingRemovedSections(),
                    sectionBuildPipeline.pendingSectionBuilds(),
                    sectionBuildPipeline.completedSectionBuildsWaiting(),
                    sectionBudgetThisFrame,
                    adaptiveSectionSnapshotsPerFrame,
                    maxSectionSnapshotsPerFrame,
                    maxCompletedSectionBuildsPerFrame,
                    stillPending
            );
            if (cacheResult.overBudget() || geometryResult.overBudget() || meshResult.overBudget()) {
                MCVulkanRT.LOGGER.warn(
                        "renderer cache budget pressure: material={}/{}, geometry={}/{}, mesh={}/{}",
                        cacheResult.cachedEstimatedBytes(),
                        cacheResult.budgetBytes(),
                        geometryResult.cachedEstimatedBytes(),
                        geometryResult.budgetBytes(),
                        meshResult.cachedEstimatedBytes(),
                        meshResult.budgetBytes()
                );
            }
        }
        return update;
    }

    public RendererFrameUpdate lastChangedUpdate() {
        return lastChangedUpdate.get();
    }

    public void updateFrameState(RendererFrameState frameState) {
        latestFrameState.set(Objects.requireNonNull(frameState, "frameState"));
    }

    public String summary() {
        return "drainedFrames=" + drainedFrames.get()
                + ", changedBatches=" + changedBatches.get()
                + ", fullResyncBatches=" + fullResyncBatches.get()
                + ", budgetLimitedBatches=" + budgetLimitedBatches.get()
                + ", submittedSectionBuilds=" + submittedSectionBuilds.get()
                + ", completedSectionBuilds=" + completedSectionBuilds.get()
                + ", staleCompletedSectionBuilds=" + staleCompletedSectionBuilds.get()
                + ", pendingSceneSections=" + pendingSceneWork.pendingSectionSnapshots()
                + ", pendingSceneRemovals=" + pendingSceneWork.pendingRemovedSections()
                + ", " + latestFrameState.get().asLogFragment()
                + ", adaptiveSectionSnapshotsPerFrame=" + adaptiveSectionSnapshotsPerFrame
                + ", maxSectionSnapshotsPerFrame=" + maxSectionSnapshotsPerFrame
                + ", maxCompletedSectionBuildsPerFrame=" + maxCompletedSectionBuildsPerFrame
                + ", maxCpuBuildsInFlight=" + budget.maxCpuBuildsInFlight()
                + ", maxCompletedBuildsWaiting=" + budget.maxCompletedBuildsWaiting()
                + ", " + sectionBuildPipeline.summary("sectionBuildPipeline")
                + ", " + sectionMaterialCache.summary().asLogFragment()
                + ", " + sectionGeometryCache.summary().asLogFragment()
                + ", " + sectionMeshCache.summary().asLogFragment();
    }

    @Override
    public void close() {
        pendingSceneWork.clear();
        sectionBuildGenerations.clear();
        sectionBuildPipeline.close();
    }

    private static boolean shouldLog(long count, long interval) {
        return count <= INITIAL_VERBOSE_BATCHES || count % interval == 0;
    }

    private void invalidateStaleBuilds(SceneUpdateBatch submissionBatch) {
        if (submissionBatch.fullResyncRequested()) {
            sectionBuildPipeline.cancelAll();
            sectionBuildGenerations.clear();
        }
        for (SectionKey key : submissionBatch.removedSections()) {
            sectionBuildPipeline.cancel(key);
            sectionBuildGenerations.remove(key);
        }
    }

    private CompletedBuildBatch drainCompletedBuilds(int maxResults) {
        List<AsyncSectionBuildPipeline.CompletedSectionBuild> completed = sectionBuildPipeline.drainCompleted(maxResults);
        Map<SectionKey, SectionVoxelSnapshot> snapshots = new LinkedHashMap<>();
        Map<SectionKey, SectionEncodedSnapshot> encodedSections = new LinkedHashMap<>();
        Map<SectionKey, SectionGeometrySnapshot> geometrySections = new LinkedHashMap<>();
        Map<SectionKey, SectionTriangleMesh> meshes = new LinkedHashMap<>();
        int staleResults = 0;

        for (AsyncSectionBuildPipeline.CompletedSectionBuild result : completed) {
            Long expectedGeneration = sectionBuildGenerations.get(result.key());
            if (expectedGeneration == null || expectedGeneration.longValue() != result.generation()) {
                staleResults++;
                continue;
            }
            sectionBuildGenerations.remove(result.key());
            snapshots.put(result.key(), result.snapshot());
            encodedSections.put(result.key(), result.encoded());
            geometrySections.put(result.key(), result.geometry());
            meshes.put(result.key(), result.mesh());
        }

        if (!snapshots.isEmpty()) {
            completedSectionBuilds.addAndGet(snapshots.size());
        }
        if (staleResults > 0) {
            staleCompletedSectionBuilds.addAndGet(staleResults);
        }
        return new CompletedBuildBatch(snapshots, encodedSections, geometrySections, meshes, staleResults);
    }

    private SceneUpdateBatch buildFrameBatch(SceneUpdateBatch submissionBatch, CompletedBuildBatch completedBuildBatch) {
        Set<SectionKey> dirtySections = new HashSet<>(completedBuildBatch.snapshots().keySet());
        Set<ChunkKey> dirtyChunks = new HashSet<>();
        for (SectionKey key : dirtySections) {
            dirtyChunks.add(key.chunkKey());
        }
        return new SceneUpdateBatch(
                dirtySections,
                dirtyChunks,
                submissionBatch.removedSections(),
                submissionBatch.unloadedChunks(),
                completedBuildBatch.snapshots(),
                submissionBatch.fullResyncRequested(),
                submissionBatch.totalSectionDirtyMarks(),
                submissionBatch.totalBlockMutationMarks(),
                submissionBatch.totalChunkPacketReplacementMarks(),
                submissionBatch.totalChunkSnapshotReplacements(),
                submissionBatch.totalChunkUnloadMarks(),
                submissionBatch.totalSectionSnapshotRemovals(),
                submissionBatch.totalFullResyncRequests()
        );
    }

    private int submitSectionBuilds(SceneUpdateBatch submissionBatch) {
        int submitted = 0;
        List<SectionVoxelSnapshot> deferredSnapshots = new ArrayList<>();
        for (SectionVoxelSnapshot snapshot : submissionBatch.sectionSnapshots().values()) {
            if (!sectionBuildPipeline.acceptsMoreWork(
                    budget.maxCpuBuildsInFlight(),
                    budget.maxCompletedBuildsWaiting()
            )) {
                deferredSnapshots.add(snapshot);
                continue;
            }
            long generation = nextSectionBuildGeneration();
            sectionBuildGenerations.put(snapshot.key(), generation);
            sectionBuildPipeline.submit(snapshot, generation);
            submitted++;
        }
        pendingSceneWork.requeueFront(deferredSnapshots);
        if (submitted > 0) {
            submittedSectionBuilds.addAndGet(submitted);
        }
        return submitted;
    }

    private int completedBuildDrainBudgetThisFrame() {
        int completedWaiting = sectionBuildPipeline.completedSectionBuildsWaiting();
        if (completedWaiting <= maxCompletedSectionBuildsPerFrame) {
            return maxCompletedSectionBuildsPerFrame;
        }

        int resultsToResumeSubmissions = Math.max(
                0,
                completedWaiting - budget.maxCompletedBuildsWaiting() + 1
        );
        int burstLimit = Math.max(
                maxCompletedSectionBuildsPerFrame,
                Math.min(
                        budget.maxCpuBuildsInFlight(),
                        Math.max(budget.maxCompletedBuildsWaiting() + 1, adaptiveSectionSnapshotsPerFrame)
                )
        );
        return Math.min(
                completedWaiting,
                Math.min(burstLimit, Math.max(maxCompletedSectionBuildsPerFrame, resultsToResumeSubmissions))
        );
    }

    private int sectionSubmissionBudgetThisFrame(int completedDrainBudgetThisFrame) {
        int availableSlots = sectionBuildPipeline.availableSubmissionSlotsAfterDrainingCompleted(
                budget.maxCpuBuildsInFlight(),
                budget.maxCompletedBuildsWaiting(),
                completedDrainBudgetThisFrame
        );
        if (availableSlots <= 0) {
            return 0;
        }
        return Math.min(adaptiveSectionSnapshotsPerFrame, availableSlots);
    }

    private long nextSectionBuildGeneration() {
        if (nextSectionBuildGeneration == Long.MAX_VALUE) {
            sectionBuildPipeline.cancelAll();
            sectionBuildGenerations.clear();
            nextSectionBuildGeneration = 1L;
        }
        return nextSectionBuildGeneration++;
    }

    private void adjustSectionBudget(long updateNanos, int builtSections) {
        if (builtSections <= 0 || maxSectionSnapshotsPerFrame <= MIN_SECTION_SNAPSHOTS_PER_FRAME) {
            return;
        }
        if (updateNanos > HIGH_UPDATE_NANOS) {
            adaptiveSectionSnapshotsPerFrame = Math.max(
                    MIN_SECTION_SNAPSHOTS_PER_FRAME,
                    Math.max(1, adaptiveSectionSnapshotsPerFrame / 2)
            );
            return;
        }
        if (updateNanos < TARGET_UPDATE_NANOS && adaptiveSectionSnapshotsPerFrame < maxSectionSnapshotsPerFrame) {
            adaptiveSectionSnapshotsPerFrame = Math.min(
                    maxSectionSnapshotsPerFrame,
                    adaptiveSectionSnapshotsPerFrame + MIN_SECTION_SNAPSHOTS_PER_FRAME
            );
        }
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

    private static int defaultSectionBuildThreads() {
        int processors = Runtime.getRuntime().availableProcessors();
        int availableForRenderer = Math.max(1, processors - RESERVED_SYSTEM_THREADS);
        return Math.max(1, Math.min(MAX_DEFAULT_SECTION_BUILD_THREADS, availableForRenderer / 2));
    }

    private record CompletedBuildBatch(
            Map<SectionKey, SectionVoxelSnapshot> snapshots,
            Map<SectionKey, SectionEncodedSnapshot> encodedSections,
            Map<SectionKey, SectionGeometrySnapshot> geometrySections,
            Map<SectionKey, SectionTriangleMesh> meshes,
            int staleResults
    ) {
        private CompletedBuildBatch {
            snapshots = Map.copyOf(Objects.requireNonNull(snapshots, "snapshots"));
            encodedSections = Map.copyOf(Objects.requireNonNull(encodedSections, "encodedSections"));
            geometrySections = Map.copyOf(Objects.requireNonNull(geometrySections, "geometrySections"));
            meshes = Map.copyOf(Objects.requireNonNull(meshes, "meshes"));
            if (!snapshots.keySet().equals(encodedSections.keySet())
                    || !snapshots.keySet().equals(geometrySections.keySet())
                    || !snapshots.keySet().equals(meshes.keySet())) {
                throw new IllegalArgumentException("completed build batch maps must share keys");
            }
            if (staleResults < 0) {
                throw new IllegalArgumentException("staleResults must be non-negative");
            }
        }

        int size() {
            return snapshots.size();
        }
    }

    private static final class PendingSceneWork {
        private final LinkedHashMap<SectionKey, SectionVoxelSnapshot> pendingSnapshots = new LinkedHashMap<>();
        private final Set<SectionKey> pendingRemovedSections = new HashSet<>();
        private final Set<ChunkKey> pendingUnloadedChunks = new HashSet<>();
        private boolean pendingFullResync;
        private long totalSectionDirtyMarks;
        private long totalBlockMutationMarks;
        private long totalChunkPacketReplacementMarks;
        private long totalChunkSnapshotReplacements;
        private long totalChunkUnloadMarks;
        private long totalSectionSnapshotRemovals;
        private long totalFullResyncRequests;

        void ingest(SceneUpdateBatch batch) {
            Objects.requireNonNull(batch, "batch");
            captureTotals(batch);
            if (!batch.hasChanges()) {
                return;
            }
            if (batch.fullResyncRequested()) {
                pendingSnapshots.clear();
                pendingRemovedSections.clear();
                pendingUnloadedChunks.clear();
                pendingFullResync = true;
            }

            for (SectionKey key : batch.removedSections()) {
                pendingSnapshots.remove(key);
                pendingRemovedSections.add(key);
            }
            pendingUnloadedChunks.addAll(batch.unloadedChunks());

            for (SectionVoxelSnapshot snapshot : batch.sectionSnapshots().values()) {
                pendingRemovedSections.remove(snapshot.key());
                pendingSnapshots.put(snapshot.key(), snapshot);
            }
        }

        SceneUpdateBatch drainFrame(int maxSectionSnapshots) {
            if (maxSectionSnapshots < 0) {
                throw new IllegalArgumentException("maxSectionSnapshots must not be negative");
            }

            Map<SectionKey, SectionVoxelSnapshot> selectedSnapshots = new LinkedHashMap<>();
            var iterator = pendingSnapshots.entrySet().iterator();
            while (iterator.hasNext() && selectedSnapshots.size() < maxSectionSnapshots) {
                Map.Entry<SectionKey, SectionVoxelSnapshot> entry = iterator.next();
                selectedSnapshots.put(entry.getKey(), entry.getValue());
                iterator.remove();
            }

            Set<SectionKey> removedSections = Set.copyOf(pendingRemovedSections);
            pendingRemovedSections.clear();
            Set<ChunkKey> unloadedChunks = Set.copyOf(pendingUnloadedChunks);
            pendingUnloadedChunks.clear();
            boolean fullResyncRequested = pendingFullResync;
            pendingFullResync = false;

            Set<SectionKey> dirtySections = new HashSet<>(selectedSnapshots.keySet());
            Set<ChunkKey> dirtyChunks = new HashSet<>();
            for (SectionKey key : dirtySections) {
                dirtyChunks.add(key.chunkKey());
            }

            return new SceneUpdateBatch(
                    dirtySections,
                    dirtyChunks,
                    removedSections,
                    unloadedChunks,
                    selectedSnapshots,
                    fullResyncRequested,
                    totalSectionDirtyMarks,
                    totalBlockMutationMarks,
                    totalChunkPacketReplacementMarks,
                    totalChunkSnapshotReplacements,
                    totalChunkUnloadMarks,
                    totalSectionSnapshotRemovals,
                    totalFullResyncRequests
            );
        }

        boolean hasPendingWork() {
            return pendingFullResync
                    || !pendingSnapshots.isEmpty()
                    || !pendingRemovedSections.isEmpty()
                    || !pendingUnloadedChunks.isEmpty();
        }

        int pendingSectionSnapshots() {
            return pendingSnapshots.size();
        }

        int pendingRemovedSections() {
            return pendingRemovedSections.size();
        }

        void requeueFront(List<SectionVoxelSnapshot> snapshots) {
            Objects.requireNonNull(snapshots, "snapshots");
            if (snapshots.isEmpty()) {
                return;
            }
            LinkedHashMap<SectionKey, SectionVoxelSnapshot> requeued = new LinkedHashMap<>();
            for (SectionVoxelSnapshot snapshot : snapshots) {
                Objects.requireNonNull(snapshot, "snapshot");
                requeued.put(snapshot.key(), snapshot);
            }
            for (Map.Entry<SectionKey, SectionVoxelSnapshot> entry : pendingSnapshots.entrySet()) {
                if (!requeued.containsKey(entry.getKey())) {
                    requeued.put(entry.getKey(), entry.getValue());
                }
            }
            pendingSnapshots.clear();
            pendingSnapshots.putAll(requeued);
        }

        void clear() {
            pendingSnapshots.clear();
            pendingRemovedSections.clear();
            pendingUnloadedChunks.clear();
            pendingFullResync = false;
        }

        private void captureTotals(SceneUpdateBatch batch) {
            totalSectionDirtyMarks = batch.totalSectionDirtyMarks();
            totalBlockMutationMarks = batch.totalBlockMutationMarks();
            totalChunkPacketReplacementMarks = batch.totalChunkPacketReplacementMarks();
            totalChunkSnapshotReplacements = batch.totalChunkSnapshotReplacements();
            totalChunkUnloadMarks = batch.totalChunkUnloadMarks();
            totalSectionSnapshotRemovals = batch.totalSectionSnapshotRemovals();
            totalFullResyncRequests = batch.totalFullResyncRequests();
        }
    }
}
