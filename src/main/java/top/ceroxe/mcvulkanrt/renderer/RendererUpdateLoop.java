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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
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
    private static final int DEFAULT_MAX_SECTION_SNAPSHOTS_PER_FRAME = 32;
    private static final int DEFAULT_MAX_COMPLETED_SECTION_BUILDS_PER_FRAME = 32;
    private static final long DEFAULT_MAX_COMPLETED_SECTION_BUILD_MESH_BYTES_PER_FRAME = 24L * 1024L * 1024L;
    private static final long DEFAULT_MAX_COMPLETED_SECTION_BUILD_TRIANGLES_PER_FRAME = 384_000L;
    private static final long DEFAULT_MAX_COMPLETED_SECTION_BUILD_DRAIN_MICROS_PER_FRAME = 500L;
    private static final int MAX_DEFAULT_SECTION_BUILD_THREADS = 8;
    private static final int RESERVED_SYSTEM_THREADS = 2;
    private static final int MIN_SECTION_SNAPSHOTS_PER_FRAME = 4;
    private static final int CAMERA_PRIORITY_FAIR_DRAIN_INTERVAL = 8;
    private static final int CAMERA_PRIORITY_FAIR_QUOTA_DIVISOR = 8;
    private static final long TARGET_UPDATE_NANOS = 500_000L;
    private static final long HIGH_UPDATE_NANOS = 1_000_000L;
    private static final String MAX_SECTION_SNAPSHOTS_PER_FRAME_PROPERTY =
            "mcvulkanrt.renderer.maxSectionSnapshotsPerFrame";
    private static final String MAX_COMPLETED_SECTION_BUILDS_PER_FRAME_PROPERTY =
            "mcvulkanrt.renderer.maxCompletedSectionBuildsPerFrame";
    private static final String MAX_COMPLETED_SECTION_BUILD_MESH_BYTES_PER_FRAME_PROPERTY =
            "mcvulkanrt.renderer.maxCompletedSectionBuildMeshBytesPerFrame";
    private static final String MAX_COMPLETED_SECTION_BUILD_TRIANGLES_PER_FRAME_PROPERTY =
            "mcvulkanrt.renderer.maxCompletedSectionBuildTrianglesPerFrame";
    private static final String MAX_COMPLETED_SECTION_BUILD_DRAIN_MICROS_PER_FRAME_PROPERTY =
            "mcvulkanrt.renderer.maxCompletedSectionBuildDrainMicrosPerFrame";
    private static final String SECTION_BUILD_THREADS_PROPERTY =
            "mcvulkanrt.renderer.sectionBuildThreads";

    private final SceneDatabase sceneDatabase;
    private final SectionMaterialCache sectionMaterialCache;
    private final SectionGeometryCache sectionGeometryCache;
    private final SectionMeshCache sectionMeshCache;
    private final PendingSceneWork pendingSceneWork = new PendingSceneWork();
    private final AsyncSectionBuildPipeline sectionBuildPipeline;
    private final Map<SectionKey, SectionBuildTicket> sectionBuildGenerations = new HashMap<>();
    private final int maxSectionSnapshotsPerFrame;
    private final int maxCompletedSectionBuildsPerFrame;
    private final long maxCompletedSectionBuildMeshBytesPerFrame;
    private final long maxCompletedSectionBuildTrianglesPerFrame;
    private final long maxCompletedSectionBuildDrainNanosPerFrame;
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
    private final AtomicReference<DynamicRenderScene> pendingDynamicScene =
            new AtomicReference<>(DynamicRenderScene.empty());
    private final AtomicReference<VanillaLightmapState> latestVanillaLightmapState =
            new AtomicReference<>(VanillaLightmapState.unknown());
    private final DynamicRenderSceneCollector dynamicSceneCollector = new DynamicRenderSceneCollector();
    private final AtomicLong submittedDynamicScenes = new AtomicLong();
    private final AtomicLong submittedDynamicFacts = new AtomicLong();
    private final AtomicLong drainedDynamicScenes = new AtomicLong();
    private final AtomicLong drainedDynamicElements = new AtomicLong();
    private long lastDrainedLightmapRevision;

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
        this.maxCompletedSectionBuildMeshBytesPerFrame = positiveLongProperty(
                MAX_COMPLETED_SECTION_BUILD_MESH_BYTES_PER_FRAME_PROPERTY,
                DEFAULT_MAX_COMPLETED_SECTION_BUILD_MESH_BYTES_PER_FRAME
        );
        this.maxCompletedSectionBuildTrianglesPerFrame = positiveLongProperty(
                MAX_COMPLETED_SECTION_BUILD_TRIANGLES_PER_FRAME_PROPERTY,
                DEFAULT_MAX_COMPLETED_SECTION_BUILD_TRIANGLES_PER_FRAME
        );
        this.maxCompletedSectionBuildDrainNanosPerFrame = positiveLongProperty(
                MAX_COMPLETED_SECTION_BUILD_DRAIN_MICROS_PER_FRAME_PROPERTY,
                DEFAULT_MAX_COMPLETED_SECTION_BUILD_DRAIN_MICROS_PER_FRAME
        ) * 1_000L;
        this.logUpdates = logUpdates;
        this.adaptiveSectionSnapshotsPerFrame = maxSectionSnapshotsPerFrame;
        this.sectionBuildPipeline = new AsyncSectionBuildPipeline(sectionBuildThreads);
    }

    public RendererFrameUpdate drainFrameUpdates() {
        drainedFrames.incrementAndGet();
        RendererFrameState frameState = latestFrameState.get();
        DynamicRenderScene dynamicScene = drainDynamicScene(frameState);
        pendingSceneWork.ingest(sceneDatabase.drainPendingUpdates());
        int completedDrainBudgetThisFrame = completedBuildDrainBudgetThisFrame();
        int sectionBudgetThisFrame = sectionSubmissionBudgetThisFrame(completedDrainBudgetThisFrame);
        SceneUpdateBatch submissionBatch = pendingSceneWork.drainFrame(sectionBudgetThisFrame, frameState);
        invalidateStaleBuilds(submissionBatch);
        CompletedBuildBatch completedBuildBatch = drainCompletedBuilds(completedDrainBudgetThisFrame);
        SceneUpdateBatch batch = buildFrameBatch(submissionBatch, completedBuildBatch);
        int submittedBuilds = submitSectionBuilds(submissionBatch);
        boolean stillPending = pendingSceneWork.hasPendingWork() || sectionBuildPipeline.hasPendingWork();
        if (!batch.hasChanges()) {
            if (stillPending) {
                budgetLimitedBatches.incrementAndGet();
            }
            if (dynamicScene.hasSceneUpdate()) {
                RendererFrameUpdate update =
                        RendererFrameUpdate.dynamicOnly(batch, frameState, backlogSnapshot(), dynamicScene);
                lastChangedUpdate.set(update);
                long changed = changedBatches.incrementAndGet();
                drainedDynamicScenes.incrementAndGet();
                drainedDynamicElements.addAndGet(dynamicScene.totalElements());
                if (logUpdates && shouldLog(changed, UPDATE_LOG_INTERVAL)) {
                    MCVulkanRT.LOGGER.info(
                            "renderer dynamic-only update drained count={}, {}, {}, pendingSceneSections={}, pendingSceneRemovals={}, pendingCpuBuilds={}, completedCpuBuildsWaiting={}, budgetLimited={}",
                            changed,
                            dynamicScene.asLogFragment(),
                            update.commitPlan().asLogFragment(),
                            pendingSceneWork.pendingSectionSnapshots(),
                            pendingSceneWork.pendingRemovedSections(),
                            sectionBuildPipeline.pendingSectionBuilds(),
                            sectionBuildPipeline.completedSectionBuildsWaiting(),
                            stillPending
                    );
                }
                return update;
            }
            return RendererFrameUpdate.empty(batch, frameState, backlogSnapshot());
        }

        long updateStartNanos = System.nanoTime();
        Map<SectionKey, SectionEncodedSnapshot> encodedFrameSections =
                encodedSectionsForFrame(batch, completedBuildBatch.encodedSections());
        SectionMaterialCache.ApplyResult cacheResult = sectionMaterialCache.applyPrepared(
                batch,
                encodedFrameSections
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

        RendererFrameUpdate update = new RendererFrameUpdate(
                batch,
                cacheResult,
                geometryResult,
                meshResult,
                frameState,
                backlogSnapshot(),
                dynamicScene
        );
        lastChangedUpdate.set(update);
        long changed = changedBatches.incrementAndGet();
        if (dynamicScene.hasSceneUpdate()) {
            drainedDynamicScenes.incrementAndGet();
            drainedDynamicElements.addAndGet(dynamicScene.totalElements());
        }
        if (batch.fullResyncRequested()) {
            fullResyncBatches.incrementAndGet();
        }
        if (stillPending) {
            budgetLimitedBatches.incrementAndGet();
        }
        if (logUpdates && shouldLog(changed, UPDATE_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "renderer update batch drained count={}, {}, {}, {}, encodedSections={}, removedMaterialSections={}, cachedSections={}, {}, builtGeometrySections={}, removedGeometrySections={}, facesInBatch={}, builtMeshSections={}, removedMeshSections={}, trianglesInBatch={}, updateMillis={}, submittedSectionBuilds={}, completedSectionBuilds={}, staleCompletedSectionBuilds={}, pendingSceneSections={}, pendingSceneRemovals={}, pendingCpuBuilds={}, completedCpuBuildsWaiting={}, sectionBudgetThisFrame={}, nextSectionBudget={}, maxSectionSnapshotsPerFrame={}, maxCompletedSectionBuildsPerFrame={}, budgetLimited={}",
                    changed,
                    batch.summary(),
                    dynamicScene.asLogFragment(),
                    update.commitPlan().asLogFragment(),
                    cacheResult.encodedInBatch(),
                    cacheResult.removedInBatch(),
                    cacheResult.cachedSections(),
                    cacheResult.materialFacts().asLogFragment(),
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

    private static Map<SectionKey, SectionEncodedSnapshot> encodedSectionsForFrame(
            SceneUpdateBatch batch,
            Map<SectionKey, SectionEncodedSnapshot> completedEncodedSections
    ) {
        Map<SectionKey, SectionEncodedSnapshot> encodedSections = new LinkedHashMap<>(completedEncodedSections);
        for (SectionVoxelSnapshot snapshot : batch.sectionSnapshots().values()) {
            if (!encodedSections.containsKey(snapshot.key())) {
                encodedSections.put(snapshot.key(), SectionEncodedSnapshot.encode(snapshot));
            }
        }
        return encodedSections;
    }

    public RendererFrameUpdate lastChangedUpdate() {
        return lastChangedUpdate.get();
    }

    RendererFrameState latestFrameState() {
        return latestFrameState.get();
    }

    public void submitDynamicScene(DynamicRenderScene dynamicScene) {
        DynamicRenderScene scene = Objects.requireNonNull(dynamicScene, "dynamicScene");
        pendingDynamicScene.set(scene);
        if (scene.hasSceneUpdate()) {
            submittedDynamicScenes.incrementAndGet();
        }
    }

    public void beginDynamicFrameCollection() {
        dynamicSceneCollector.beginFrameCollection();
    }

    public void endDynamicFrameCollection() {
        dynamicSceneCollector.endFrameCollection();
    }

    public void submitDynamicPrimitive(DynamicRenderScene.DynamicPrimitive primitive) {
        dynamicSceneCollector.submitPrimitive(primitive);
        submittedDynamicFacts.incrementAndGet();
    }

    public void submitDynamicParticle(DynamicRenderScene.BillboardParticle particle) {
        dynamicSceneCollector.submitParticle(particle);
        submittedDynamicFacts.incrementAndGet();
    }

    public void submitDynamicBeam(DynamicRenderScene.Beam beam) {
        dynamicSceneCollector.submitBeam(beam);
        submittedDynamicFacts.incrementAndGet();
    }

    public void submitDynamicWeatherColumn(DynamicRenderScene.WeatherColumn column) {
        dynamicSceneCollector.submitWeatherColumn(column);
        submittedDynamicFacts.incrementAndGet();
    }

    public void submitDynamicCelestialBody(DynamicRenderScene.CelestialBody body) {
        dynamicSceneCollector.submitCelestialBody(body);
        submittedDynamicFacts.incrementAndGet();
    }

    public void submitDynamicLight(DynamicRenderScene.SceneLight light) {
        dynamicSceneCollector.submitLight(light);
        submittedDynamicFacts.incrementAndGet();
    }

    public void submitDynamicEnvironmentState(DynamicRenderScene.EnvironmentState state) {
        dynamicSceneCollector.submitEnvironmentState(state);
        submittedDynamicFacts.incrementAndGet();
    }

    public void clearDynamicScene() {
        dynamicSceneCollector.requestClear();
        submittedDynamicScenes.incrementAndGet();
    }

    public void resetWorldState() {
        pendingSceneWork.clear();
        sectionBuildPipeline.cancelAll();
        sectionBuildGenerations.clear();
        pendingDynamicScene.set(DynamicRenderScene.empty());
        dynamicSceneCollector.reset();
        latestFrameState.set(RendererFrameState.unavailable());
        latestVanillaLightmapState.set(VanillaLightmapState.unknown());
        lastDrainedLightmapRevision = 0L;
    }

    private DynamicRenderScene drainDynamicScene(RendererFrameState frameState) {
        VanillaLightmapState lightmapState = latestVanillaLightmapState.get();
        DynamicRenderScene directScene = pendingDynamicScene.getAndSet(DynamicRenderScene.empty());
        if (directScene.hasSceneUpdate()) {
            dynamicSceneCollector.discardPending();
            DynamicRenderScene merged = directScene.lightmapState().known()
                    ? directScene
                    : directScene.withLightmapState(lightmapState);
            lastDrainedLightmapRevision = Math.max(lastDrainedLightmapRevision, merged.lightmapState().revision());
            dynamicSceneCollector.rememberRetainedRenderContent(merged.hasRenderContent());
            return merged;
        }
        DynamicRenderScene collectedScene = dynamicSceneCollector.drain(frameState);
        if (collectedScene.hasSceneUpdate()) {
            DynamicRenderScene merged = collectedScene.withLightmapState(lightmapState);
            lastDrainedLightmapRevision = Math.max(lastDrainedLightmapRevision, merged.lightmapState().revision());
            dynamicSceneCollector.rememberRetainedRenderContent(merged.hasRenderContent());
            return merged;
        }
        if (lightmapState.revision() > lastDrainedLightmapRevision) {
            lastDrainedLightmapRevision = lightmapState.revision();
            return new DynamicRenderScene(
                    lightmapState.revision(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    lightmapState
            );
        }
        return DynamicRenderScene.empty();
    }

    public void updateFrameState(RendererFrameState frameState) {
        latestFrameState.set(Objects.requireNonNull(frameState, "frameState"));
    }

    public void updateVanillaLightmapState(VanillaLightmapState lightmapState) {
        latestVanillaLightmapState.set(Objects.requireNonNull(lightmapState, "lightmapState"));
    }

    public String summary() {
        return "drainedFrames=" + drainedFrames.get()
                + ", changedBatches=" + changedBatches.get()
                + ", fullResyncBatches=" + fullResyncBatches.get()
                + ", budgetLimitedBatches=" + budgetLimitedBatches.get()
                + ", submittedSectionBuilds=" + submittedSectionBuilds.get()
                + ", completedSectionBuilds=" + completedSectionBuilds.get()
                + ", staleCompletedSectionBuilds=" + staleCompletedSectionBuilds.get()
                + ", submittedDynamicScenes=" + submittedDynamicScenes.get()
                + ", submittedDynamicFacts=" + submittedDynamicFacts.get()
                + ", drainedDynamicScenes=" + drainedDynamicScenes.get()
                + ", drainedDynamicElements=" + drainedDynamicElements.get()
                + ", pendingDynamicElements=" + (pendingDynamicScene.get().totalElements()
                + dynamicSceneCollector.pendingElements())
                + ", " + dynamicSceneCollector.lastDrainSummary().asLogFragment()
                + ", " + latestVanillaLightmapState.get().asLogFragment()
                + ", pendingSceneSections=" + pendingSceneWork.pendingSectionSnapshots()
                + ", pendingSceneRemovals=" + pendingSceneWork.pendingRemovedSections()
                + ", " + latestFrameState.get().asLogFragment()
                + ", adaptiveSectionSnapshotsPerFrame=" + adaptiveSectionSnapshotsPerFrame
                + ", maxSectionSnapshotsPerFrame=" + maxSectionSnapshotsPerFrame
                + ", maxCompletedSectionBuildsPerFrame=" + maxCompletedSectionBuildsPerFrame
                + ", maxCompletedSectionBuildMeshBytesPerFrame=" + maxCompletedSectionBuildMeshBytesPerFrame
                + ", maxCompletedSectionBuildTrianglesPerFrame=" + maxCompletedSectionBuildTrianglesPerFrame
                + ", maxCompletedSectionBuildDrainMicrosPerFrame=" + maxCompletedSectionBuildDrainNanosPerFrame / 1_000L
                + ", maxCpuBuildsInFlight=" + budget.maxCpuBuildsInFlight()
                + ", maxCompletedBuildsWaiting=" + budget.maxCompletedBuildsWaiting()
                + ", " + sectionBuildPipeline.summary("sectionBuildPipeline")
                + ", " + sectionMaterialCache.summary().asLogFragment()
                + ", " + sectionGeometryCache.summary().asLogFragment()
                + ", " + sectionMeshCache.summary().asLogFragment();
    }

    public BacklogSnapshot backlogSnapshot() {
        SectionMeshCache.Summary meshSummary = sectionMeshCache.summary();
        return new BacklogSnapshot(
                pendingSceneWork.pendingSectionSnapshots(),
                pendingSceneWork.pendingRemovedSections(),
                sectionBuildPipeline.pendingSectionBuilds(),
                sectionBuildPipeline.completedSectionBuildsWaiting(),
                adaptiveSectionSnapshotsPerFrame,
                maxSectionSnapshotsPerFrame,
                maxCompletedSectionBuildsPerFrame,
                budget.maxCpuBuildsInFlight(),
                budget.maxCompletedBuildsWaiting(),
                meshSummary.cachedRenderableSections(),
                meshSummary.knownRenderableSections(),
                meshSummary.totalEvictedSections()
        );
    }

    Set<SectionKey> snapshotPendingTerrainSectionKeys() {
        Set<SectionKey> pendingKeys = new HashSet<>(sceneDatabase.snapshotPendingSectionKeys());
        pendingKeys.addAll(pendingSceneWork.snapshotPendingSectionKeys());
        pendingKeys.addAll(sectionBuildGenerations.keySet());
        return Set.copyOf(pendingKeys);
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
        long deadlineNanos = System.nanoTime() + maxCompletedSectionBuildDrainNanosPerFrame;
        List<AsyncSectionBuildPipeline.CompletedSectionBuild> completed = sectionBuildPipeline.drainCompleted(
                maxResults,
                maxCompletedSectionBuildMeshBytesPerFrame,
                maxCompletedSectionBuildTrianglesPerFrame,
                deadlineNanos
        );
        Map<SectionKey, SectionVoxelSnapshot> snapshots = new LinkedHashMap<>();
        Map<SectionKey, SectionEncodedSnapshot> encodedSections = new LinkedHashMap<>();
        Map<SectionKey, SectionGeometrySnapshot> geometrySections = new LinkedHashMap<>();
        Map<SectionKey, SectionTriangleMesh> meshes = new LinkedHashMap<>();
        Map<SectionKey, Integer> sourceFlags = new LinkedHashMap<>();
        int staleResults = 0;

        for (AsyncSectionBuildPipeline.CompletedSectionBuild result : completed) {
            SectionBuildTicket ticket = sectionBuildGenerations.get(result.key());
            if (ticket == null || ticket.generation() != result.generation()) {
                staleResults++;
                continue;
            }
            sectionBuildGenerations.remove(result.key());
            snapshots.put(result.key(), result.snapshot());
            encodedSections.put(result.key(), result.encoded());
            geometrySections.put(result.key(), result.geometry());
            meshes.put(result.key(), result.mesh());
            if (ticket.sourceFlags() != 0) {
                sourceFlags.put(result.key(), ticket.sourceFlags());
            }
        }

        if (!snapshots.isEmpty()) {
            completedSectionBuilds.addAndGet(snapshots.size());
        }
        if (staleResults > 0) {
            staleCompletedSectionBuilds.addAndGet(staleResults);
        }
        return new CompletedBuildBatch(snapshots, encodedSections, geometrySections, meshes, sourceFlags, staleResults);
    }

    private SceneUpdateBatch buildFrameBatch(SceneUpdateBatch submissionBatch, CompletedBuildBatch completedBuildBatch) {
        Map<SectionKey, SectionVoxelSnapshot> frameSnapshots = new LinkedHashMap<>();
        Map<SectionKey, Integer> frameSourceFlags = new HashMap<>();
        for (SectionVoxelSnapshot snapshot : submissionBatch.sectionSnapshots().values()) {
            if (submissionBatch.hasMaterialOnlySourceForSection(snapshot.key())) {
                frameSnapshots.put(snapshot.key(), snapshot);
                frameSourceFlags.put(snapshot.key(), submissionBatch.sourceFlagsForSection(snapshot.key()));
            }
        }
        frameSnapshots.putAll(completedBuildBatch.snapshots());
        frameSourceFlags.putAll(completedBuildBatch.sourceFlags());
        Set<SectionKey> dirtySections = new HashSet<>(frameSnapshots.keySet());
        Set<ChunkKey> dirtyChunks = new HashSet<>();
        for (SectionKey key : dirtySections) {
            dirtyChunks.add(key.chunkKey());
        }
        for (SectionKey key : submissionBatch.removedSections()) {
            int flags = submissionBatch.sourceFlagsForSection(key);
            if (flags != 0) {
                frameSourceFlags.put(key, flags);
            }
        }
        return new SceneUpdateBatch(
                dirtySections,
                dirtyChunks,
                submissionBatch.removedSections(),
                submissionBatch.unloadedChunks(),
                frameSnapshots,
                submissionBatch.fullResyncRequested(),
                submissionBatch.totalSectionDirtyMarks(),
                submissionBatch.totalBlockMutationMarks(),
                submissionBatch.totalChunkPacketReplacementMarks(),
                submissionBatch.totalChunkSnapshotReplacements(),
                submissionBatch.totalChunkUnloadMarks(),
                submissionBatch.totalSectionSnapshotRemovals(),
                submissionBatch.totalFullResyncRequests(),
                submissionBatch.batchSourceFlags(),
                frameSourceFlags
        );
    }

    private int submitSectionBuilds(SceneUpdateBatch submissionBatch) {
        int submitted = 0;
        List<SectionVoxelSnapshot> deferredSnapshots = new ArrayList<>();
        for (SectionVoxelSnapshot snapshot : submissionBatch.sectionSnapshots().values()) {
            if (submissionBatch.hasMaterialOnlySourceForSection(snapshot.key())) {
                continue;
            }
            if (!sectionBuildPipeline.acceptsMoreWork(
                    budget.maxCpuBuildsInFlight(),
                    budget.maxCompletedBuildsWaiting()
            )) {
                deferredSnapshots.add(snapshot);
                continue;
            }
            long generation = nextSectionBuildGeneration();
            sectionBuildGenerations.put(
                    snapshot.key(),
                    new SectionBuildTicket(generation, submissionBatch.sourceFlagsForSection(snapshot.key()))
            );
            sectionBuildPipeline.submit(snapshot, generation, sceneDatabase.snapshotSectionNeighborhood(snapshot.key()));
            submitted++;
        }
        pendingSceneWork.requeueFront(deferredSnapshots, submissionBatch);
        if (submitted > 0) {
            submittedSectionBuilds.addAndGet(submitted);
        }
        return submitted;
    }

    private int completedBuildDrainBudgetThisFrame() {
        int completedWaiting = sectionBuildPipeline.completedSectionBuildsWaiting();
        if (completedWaiting <= 0) {
            return maxCompletedSectionBuildsPerFrame;
        }
        return Math.min(completedWaiting, maxCompletedSectionBuildsPerFrame);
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

    private static int defaultSectionBuildThreads() {
        int processors = Runtime.getRuntime().availableProcessors();
        int availableForRenderer = Math.max(1, processors - RESERVED_SYSTEM_THREADS);
        return Math.max(1, Math.min(MAX_DEFAULT_SECTION_BUILD_THREADS, availableForRenderer));
    }

    private record CompletedBuildBatch(
            Map<SectionKey, SectionVoxelSnapshot> snapshots,
            Map<SectionKey, SectionEncodedSnapshot> encodedSections,
            Map<SectionKey, SectionGeometrySnapshot> geometrySections,
            Map<SectionKey, SectionTriangleMesh> meshes,
            Map<SectionKey, Integer> sourceFlags,
            int staleResults
    ) {
        private CompletedBuildBatch {
            snapshots = Map.copyOf(Objects.requireNonNull(snapshots, "snapshots"));
            encodedSections = Map.copyOf(Objects.requireNonNull(encodedSections, "encodedSections"));
            geometrySections = Map.copyOf(Objects.requireNonNull(geometrySections, "geometrySections"));
            meshes = Map.copyOf(Objects.requireNonNull(meshes, "meshes"));
            sourceFlags = Map.copyOf(Objects.requireNonNull(sourceFlags, "sourceFlags"));
            if (!snapshots.keySet().equals(encodedSections.keySet())
                    || !snapshots.keySet().equals(geometrySections.keySet())
                    || !snapshots.keySet().equals(meshes.keySet())) {
                throw new IllegalArgumentException("completed build batch maps must share keys");
            }
            if (!snapshots.keySet().containsAll(sourceFlags.keySet())) {
                throw new IllegalArgumentException("completed build source flags require matching sections");
            }
            if (staleResults < 0) {
                throw new IllegalArgumentException("staleResults must be non-negative");
            }
        }

        int size() {
            return snapshots.size();
        }
    }

    private record SectionBuildTicket(long generation, int sourceFlags) {
        private SectionBuildTicket {
            if (generation <= 0L) {
                throw new IllegalArgumentException("section build generation must be positive");
            }
        }
    }

    public record BacklogSnapshot(
            int pendingSceneSections,
            int pendingSceneRemovals,
            int pendingCpuBuilds,
            int completedCpuBuildsWaiting,
            int adaptiveSectionSnapshotsPerFrame,
            int maxSectionSnapshotsPerFrame,
            int maxCompletedSectionBuildsPerFrame,
            int maxCpuBuildsInFlight,
            int maxCompletedBuildsWaiting,
            int cachedMeshSections,
            int knownRenderableMeshSections,
            long totalEvictedMeshSections
    ) {
        public BacklogSnapshot(
                int pendingSceneSections,
                int pendingSceneRemovals,
                int pendingCpuBuilds,
                int completedCpuBuildsWaiting,
                int adaptiveSectionSnapshotsPerFrame,
                int maxSectionSnapshotsPerFrame,
                int maxCompletedSectionBuildsPerFrame,
                int maxCpuBuildsInFlight,
                int maxCompletedBuildsWaiting
        ) {
            this(
                    pendingSceneSections,
                    pendingSceneRemovals,
                    pendingCpuBuilds,
                    completedCpuBuildsWaiting,
                    adaptiveSectionSnapshotsPerFrame,
                    maxSectionSnapshotsPerFrame,
                    maxCompletedSectionBuildsPerFrame,
                    maxCpuBuildsInFlight,
                    maxCompletedBuildsWaiting,
                    0,
                    0,
                    0L
            );
        }

        public BacklogSnapshot {
            requireNonNegative(pendingSceneSections, "pendingSceneSections");
            requireNonNegative(pendingSceneRemovals, "pendingSceneRemovals");
            requireNonNegative(pendingCpuBuilds, "pendingCpuBuilds");
            requireNonNegative(completedCpuBuildsWaiting, "completedCpuBuildsWaiting");
            requirePositive(adaptiveSectionSnapshotsPerFrame, "adaptiveSectionSnapshotsPerFrame");
            requirePositive(maxSectionSnapshotsPerFrame, "maxSectionSnapshotsPerFrame");
            requirePositive(maxCompletedSectionBuildsPerFrame, "maxCompletedSectionBuildsPerFrame");
            requirePositive(maxCpuBuildsInFlight, "maxCpuBuildsInFlight");
            requirePositive(maxCompletedBuildsWaiting, "maxCompletedBuildsWaiting");
            requireNonNegative(cachedMeshSections, "cachedMeshSections");
            requireNonNegative(knownRenderableMeshSections, "knownRenderableMeshSections");
            if (cachedMeshSections > knownRenderableMeshSections) {
                throw new IllegalArgumentException("cachedMeshSections must not exceed knownRenderableMeshSections");
            }
            if (totalEvictedMeshSections < 0L) {
                throw new IllegalArgumentException("totalEvictedMeshSections must not be negative");
            }
        }

        public static BacklogSnapshot empty() {
            return new BacklogSnapshot(0, 0, 0, 0, 1, 1, 1, 1, 1, 0, 0, 0L);
        }

        public boolean isCpuBackpressured() {
            return pendingCpuBuilds >= maxCpuBuildsInFlight
                    || completedCpuBuildsWaiting >= maxCompletedBuildsWaiting;
        }

        public boolean hasLargeSceneBacklog() {
            long sectionBudget = Math.max(maxSectionSnapshotsPerFrame, adaptiveSectionSnapshotsPerFrame);
            return pendingSceneSections >= sectionBudget * 4L;
        }

        public boolean hasPendingRendererWork() {
            return pendingSceneSections > 0
                    || pendingSceneRemovals > 0
                    || pendingCpuBuilds > 0
                    || completedCpuBuildsWaiting > 0;
        }

        public boolean hasPresentationBlockingRendererWork() {
            return pendingSceneSections > 0
                    || pendingSceneRemovals > 0
                    || pendingCpuBuilds > 0;
        }

        public boolean hasRtCoverageGap(int builtRtSections) {
            if (builtRtSections < 0) {
                throw new IllegalArgumentException("builtRtSections must not be negative");
            }
            return rtCoverageReferenceSections() > builtRtSections;
        }

        public boolean hasUnaccountedRtCoverageGap(int builtRtSections, int pendingRtSectionBuilds) {
            if (builtRtSections < 0) {
                throw new IllegalArgumentException("builtRtSections must not be negative");
            }
            if (pendingRtSectionBuilds < 0) {
                throw new IllegalArgumentException("pendingRtSectionBuilds must not be negative");
            }
            long accountedRtSections = (long) builtRtSections + pendingRtSectionBuilds;
            return rtCoverageReferenceSections() > accountedRtSections;
        }

        public int rtCoverageReferenceSections() {
            // The RT scene must match the renderable world contract, not only the
            // still-cached CPU staging subset. Otherwise mesh eviction can hide TLAS holes.
            return knownRenderableMeshSections;
        }

        public String asLogFragment() {
            return "rendererBacklog{pendingSceneSections=" + pendingSceneSections
                    + ", pendingSceneRemovals=" + pendingSceneRemovals
                    + ", pendingCpuBuilds=" + pendingCpuBuilds
                    + ", completedCpuBuildsWaiting=" + completedCpuBuildsWaiting
                    + ", presentationBlocking=" + hasPresentationBlockingRendererWork()
                    + ", cachedRenderableMeshSections=" + cachedMeshSections
                    + ", knownRenderableMeshSections=" + knownRenderableMeshSections
                    + ", rtCoverageReferenceSections=" + rtCoverageReferenceSections()
                    + ", totalEvictedMeshSections=" + totalEvictedMeshSections
                    + "}";
        }

        private static void requireNonNegative(int value, String name) {
            if (value < 0) {
                throw new IllegalArgumentException(name + " must not be negative");
            }
        }

        private static void requirePositive(int value, String name) {
            if (value <= 0) {
                throw new IllegalArgumentException(name + " must be positive");
            }
        }
    }

    static final class PendingSceneWork {
        private final LinkedHashMap<SectionKey, PendingSnapshot> pendingSnapshots = new LinkedHashMap<>();
        private final LinkedHashMap<SectionKey, Integer> pendingRemovedSections = new LinkedHashMap<>();
        private final LinkedHashMap<ChunkKey, Integer> pendingUnloadedChunks = new LinkedHashMap<>();
        private long nextPendingSequence = 1L;
        private long cameraPriorityDrainFrames;
        private boolean pendingFullResync;
        private int pendingFullResyncSourceFlags;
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
                pendingFullResyncSourceFlags = SceneUpdateBatch.sourceFlagsForFullResync(batch.batchSourceFlags());
            }

            for (SectionKey key : batch.removedSections()) {
                pendingSnapshots.remove(key);
                pendingRemovedSections.merge(
                        key,
                        SceneUpdateBatch.sourceFlagsForRemoval(batch.sourceFlagsForSection(key)),
                        (left, right) -> left | right
                );
            }
            for (ChunkKey key : batch.unloadedChunks()) {
                pendingUnloadedChunks.merge(key, batch.batchSourceFlags(), (left, right) -> left | right);
            }

            for (SectionVoxelSnapshot snapshot : batch.sectionSnapshots().values()) {
                pendingRemovedSections.remove(snapshot.key());
                PendingSnapshot previous = pendingSnapshots.get(snapshot.key());
                long sequence = previous == null ? nextPendingSequence() : previous.sequence();
                int sourceFlags = batch.batchSourceFlags();
                int sectionSourceFlags = batch.sourceFlagsForSection(snapshot.key());
                if (sectionSourceFlags != 0) {
                    sourceFlags = sectionSourceFlags;
                }
                if (previous != null) {
                    sourceFlags |= previous.sourceFlags();
                }
                pendingSnapshots.put(snapshot.key(), new PendingSnapshot(snapshot, sequence, sourceFlags));
            }
        }

        SceneUpdateBatch drainFrame(int maxSectionSnapshots, RendererFrameState frameState) {
            if (maxSectionSnapshots < 0) {
                throw new IllegalArgumentException("maxSectionSnapshots must not be negative");
            }

            Map<SectionKey, SectionVoxelSnapshot> selectedSnapshots = new LinkedHashMap<>();
            Map<SectionKey, Integer> selectedSectionSourceFlags = new LinkedHashMap<>();
            int selectedSourceFlags = 0;
            for (SectionKey key : selectPendingSnapshotKeys(maxSectionSnapshots, frameState)) {
                PendingSnapshot pending = pendingSnapshots.remove(key);
                if (pending != null) {
                    selectedSnapshots.put(key, pending.snapshot());
                    selectedSourceFlags |= pending.sourceFlags();
                    selectedSectionSourceFlags.put(key, pending.sourceFlags());
                }
            }

            Set<SectionKey> removedSections = Set.copyOf(pendingRemovedSections.keySet());
            for (Map.Entry<SectionKey, Integer> entry : pendingRemovedSections.entrySet()) {
                selectedSourceFlags |= entry.getValue();
                selectedSectionSourceFlags.put(entry.getKey(), entry.getValue());
            }
            pendingRemovedSections.clear();
            Set<ChunkKey> unloadedChunks = Set.copyOf(pendingUnloadedChunks.keySet());
            for (int sourceFlags : pendingUnloadedChunks.values()) {
                selectedSourceFlags |= sourceFlags;
            }
            pendingUnloadedChunks.clear();
            boolean fullResyncRequested = pendingFullResync;
            pendingFullResync = false;
            if (fullResyncRequested) {
                selectedSourceFlags |= pendingFullResyncSourceFlags;
                pendingFullResyncSourceFlags = 0;
            }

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
                    totalFullResyncRequests,
                    selectedSourceFlags,
                    selectedSectionSourceFlags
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

        void requeueFront(List<SectionVoxelSnapshot> snapshots, int sourceFlags) {
            requeueFront(snapshots, key -> sourceFlags);
        }

        void requeueFront(List<SectionVoxelSnapshot> snapshots, SceneUpdateBatch sourceBatch) {
            Objects.requireNonNull(sourceBatch, "sourceBatch");
            requeueFront(snapshots, sourceBatch::sourceFlagsForSection);
        }

        private void requeueFront(List<SectionVoxelSnapshot> snapshots, SectionSourceLookup sourceLookup) {
            Objects.requireNonNull(snapshots, "snapshots");
            if (snapshots.isEmpty()) {
                return;
            }
            LinkedHashMap<SectionKey, SectionVoxelSnapshot> requeued = new LinkedHashMap<>();
            for (SectionVoxelSnapshot snapshot : snapshots) {
                Objects.requireNonNull(snapshot, "snapshot");
                requeued.put(snapshot.key(), snapshot);
            }
            LinkedHashMap<SectionKey, PendingSnapshot> requeuedPending = new LinkedHashMap<>();
            for (Map.Entry<SectionKey, SectionVoxelSnapshot> entry : requeued.entrySet()) {
                PendingSnapshot previous = pendingSnapshots.get(entry.getKey());
                int mergedSourceFlags = sourceLookup.sourceFlagsForSection(entry.getKey());
                if (previous != null) {
                    mergedSourceFlags |= previous.sourceFlags();
                }
                requeuedPending.put(
                        entry.getKey(),
                        new PendingSnapshot(entry.getValue(), requeuedPending.size() + 1L, mergedSourceFlags)
                );
            }
            for (Map.Entry<SectionKey, PendingSnapshot> entry : pendingSnapshots.entrySet()) {
                if (!requeued.containsKey(entry.getKey())) {
                    requeuedPending.put(
                            entry.getKey(),
                            new PendingSnapshot(
                                    entry.getValue().snapshot(),
                                    requeuedPending.size() + 1L,
                                    entry.getValue().sourceFlags()
                            )
                    );
                }
            }
            pendingSnapshots.clear();
            pendingSnapshots.putAll(requeuedPending);
            nextPendingSequence = requeuedPending.size() + 1L;
        }

        void clear() {
            pendingSnapshots.clear();
            pendingRemovedSections.clear();
            pendingUnloadedChunks.clear();
            pendingFullResync = false;
            pendingFullResyncSourceFlags = 0;
            nextPendingSequence = 1L;
            cameraPriorityDrainFrames = 0L;
        }

        Set<SectionKey> snapshotPendingSectionKeys() {
            Set<SectionKey> pendingKeys = new HashSet<>(pendingSnapshots.keySet());
            pendingKeys.addAll(pendingRemovedSections.keySet());
            return Set.copyOf(pendingKeys);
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

        private List<SectionKey> selectPendingSnapshotKeys(int maxSectionSnapshots, RendererFrameState frameState) {
            int selectedCount = Math.min(maxSectionSnapshots, pendingSnapshots.size());
            if (selectedCount <= 0) {
                return List.of();
            }

            RendererFrameState effectiveFrameState = frameState == null ? RendererFrameState.unavailable() : frameState;
            if (!effectiveFrameState.valid() || pendingSnapshots.size() <= selectedCount) {
                return oldestPendingSnapshotKeys(selectedCount);
            }

            cameraPriorityDrainFrames++;
            LinkedHashSet<SectionKey> selected = new LinkedHashSet<>(selectedCount);
            // Keep a small FIFO escape hatch so distant terrain still converges while the camera keeps moving.
            addOldestPendingSnapshotKeys(selected, fairDrainSlots(selectedCount));

            List<Map.Entry<SectionKey, PendingSnapshot>> prioritized = new ArrayList<>(pendingSnapshots.size());
            for (Map.Entry<SectionKey, PendingSnapshot> entry : pendingSnapshots.entrySet()) {
                if (!selected.contains(entry.getKey())) {
                    prioritized.add(entry);
                }
            }
            prioritized.sort(cameraPriorityComparator(effectiveFrameState));
            for (Map.Entry<SectionKey, PendingSnapshot> entry : prioritized) {
                if (selected.size() >= selectedCount) {
                    break;
                }
                selected.add(entry.getKey());
            }
            return new ArrayList<>(selected);
        }

        private List<SectionKey> oldestPendingSnapshotKeys(int count) {
            LinkedHashSet<SectionKey> selected = new LinkedHashSet<>(count);
            addOldestPendingSnapshotKeys(selected, count);
            return new ArrayList<>(selected);
        }

        private void addOldestPendingSnapshotKeys(Set<SectionKey> selected, int count) {
            if (count <= 0) {
                return;
            }
            for (SectionKey key : pendingSnapshots.keySet()) {
                if (selected.size() >= count || selected.size() >= pendingSnapshots.size()) {
                    return;
                }
                selected.add(key);
            }
        }

        private int fairDrainSlots(int selectedCount) {
            if (cameraPriorityDrainFrames % CAMERA_PRIORITY_FAIR_DRAIN_INTERVAL != 0L) {
                return 0;
            }
            if (selectedCount <= 1) {
                return selectedCount;
            }
            return Math.max(1, selectedCount / CAMERA_PRIORITY_FAIR_QUOTA_DIVISOR);
        }

        private long nextPendingSequence() {
            if (nextPendingSequence == Long.MAX_VALUE) {
                renumberPendingSnapshots();
            }
            return nextPendingSequence++;
        }

        private void renumberPendingSnapshots() {
            long sequence = 1L;
            for (Map.Entry<SectionKey, PendingSnapshot> entry : pendingSnapshots.entrySet()) {
                entry.setValue(new PendingSnapshot(entry.getValue().snapshot(), sequence++, entry.getValue().sourceFlags()));
            }
            nextPendingSequence = sequence;
        }
    }

    private record PendingSnapshot(SectionVoxelSnapshot snapshot, long sequence, int sourceFlags) {
        private PendingSnapshot {
            snapshot = Objects.requireNonNull(snapshot, "snapshot");
            if (sequence <= 0L) {
                throw new IllegalArgumentException("sequence must be positive");
            }
        }
    }

    @FunctionalInterface
    private interface SectionSourceLookup {
        int sourceFlagsForSection(SectionKey key);
    }

    private record CameraSection(int x, int y, int z) {
        static CameraSection from(RendererFrameState frameState) {
            return new CameraSection(
                    blockToSectionCoord(frameState.cameraX()),
                    blockToSectionCoord(frameState.cameraY()),
                    blockToSectionCoord(frameState.cameraZ())
            );
        }
    }

    private static Comparator<Map.Entry<SectionKey, PendingSnapshot>> cameraPriorityComparator(
            RendererFrameState frameState
    ) {
        CameraPriorityContext context = CameraPriorityContext.from(frameState);
        return Comparator
                .comparingLong((Map.Entry<SectionKey, PendingSnapshot> entry) ->
                        forwardVisibilityBand(entry.getKey(), context))
                .thenComparingLong(entry -> sectionManhattanDistance(entry.getKey(), context.cameraSection()))
                .thenComparingDouble(entry -> -sectionForwardProjection(entry.getKey(), context))
                .thenComparingLong(entry -> entry.getValue().sequence())
                .thenComparingInt(entry -> entry.getKey().x())
                .thenComparingInt(entry -> entry.getKey().y())
                .thenComparingInt(entry -> entry.getKey().z());
    }

    private static long sectionManhattanDistance(SectionKey key, CameraSection cameraSection) {
        return absDifference(key.x(), cameraSection.x())
                + absDifference(key.y(), cameraSection.y())
                + absDifference(key.z(), cameraSection.z());
    }

    private static long absDifference(int first, int second) {
        return Math.abs((long) first - second);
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

    private static long forwardVisibilityBand(SectionKey key, CameraPriorityContext context) {
        CameraSection cameraSection = context.cameraSection();
        if (key.x() == cameraSection.x() && key.y() == cameraSection.y() && key.z() == cameraSection.z()) {
            return 0L;
        }
        return sectionForwardProjection(key, context) >= 0.0D ? 0L : 1L;
    }

    private static double sectionForwardProjection(SectionKey key, CameraPriorityContext context) {
        double dx = sectionCenterBlockCoord(key.x()) - context.cameraX();
        double dy = sectionCenterBlockCoord(key.y()) - context.cameraY();
        double dz = sectionCenterBlockCoord(key.z()) - context.cameraZ();
        return dx * context.forwardX() + dy * context.forwardY() + dz * context.forwardZ();
    }

    private static double sectionCenterBlockCoord(int sectionCoord) {
        return sectionCoord * (double) SectionVoxelSnapshot.SECTION_SIZE
                + SectionVoxelSnapshot.SECTION_SIZE * 0.5D;
    }

    private record CameraPriorityContext(
            CameraSection cameraSection,
            double cameraX,
            double cameraY,
            double cameraZ,
            float forwardX,
            float forwardY,
            float forwardZ
    ) {
        static CameraPriorityContext from(RendererFrameState frameState) {
            return new CameraPriorityContext(
                    CameraSection.from(frameState),
                    frameState.cameraX(),
                    frameState.cameraY(),
                    frameState.cameraZ(),
                    frameState.cameraForwardX(),
                    frameState.cameraForwardY(),
                    frameState.cameraForwardZ()
            );
        }
    }
}
