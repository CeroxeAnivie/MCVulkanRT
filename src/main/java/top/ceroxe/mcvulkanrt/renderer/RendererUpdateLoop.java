package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.MCVulkanRT;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Renderer 后端的帧末更新入口。
 *
 * <p>当前阶段还没有 Vulkan backend，但仍然要先固定 update contract：hook 层只写入
 * scene database，帧末只消费不可变 batch。未来 BLAS/TLAS builder 只能接这个 batch，
 * 不能直接窥探 pending 集合。</p>
 */
public final class RendererUpdateLoop {
    private static final long INITIAL_VERBOSE_BATCHES = 8;
    private static final long UPDATE_LOG_INTERVAL = 256;

    private final SceneDatabase sceneDatabase;
    private final SectionMaterialCache sectionMaterialCache;
    private final SectionGeometryCache sectionGeometryCache;
    private final SectionMeshCache sectionMeshCache;
    private final AtomicLong drainedFrames = new AtomicLong();
    private final AtomicLong changedBatches = new AtomicLong();
    private final AtomicLong fullResyncBatches = new AtomicLong();
    private final AtomicReference<RendererFrameUpdate> lastChangedUpdate = new AtomicReference<>();

    public RendererUpdateLoop(
            SceneDatabase sceneDatabase,
            SectionMaterialCache sectionMaterialCache,
            SectionGeometryCache sectionGeometryCache,
            SectionMeshCache sectionMeshCache
    ) {
        this.sceneDatabase = Objects.requireNonNull(sceneDatabase, "sceneDatabase");
        this.sectionMaterialCache = Objects.requireNonNull(sectionMaterialCache, "sectionMaterialCache");
        this.sectionGeometryCache = Objects.requireNonNull(sectionGeometryCache, "sectionGeometryCache");
        this.sectionMeshCache = Objects.requireNonNull(sectionMeshCache, "sectionMeshCache");
    }

    public RendererFrameUpdate drainFrameUpdates() {
        drainedFrames.incrementAndGet();
        SceneUpdateBatch batch = sceneDatabase.drainPendingUpdates();
        if (!batch.hasChanges()) {
            return RendererFrameUpdate.empty(batch);
        }

        SectionMaterialCache.ApplyResult cacheResult = sectionMaterialCache.apply(batch);
        SectionGeometryCache.ApplyResult geometryResult = sectionGeometryCache.apply(
                cacheResult.encodedSections(),
                batch.removedSections(),
                batch.fullResyncRequested()
        );
        SectionMeshCache.ApplyResult meshResult = sectionMeshCache.apply(
                geometryResult.geometrySections(),
                batch.removedSections(),
                batch.fullResyncRequested()
        );
        RendererFrameUpdate update = new RendererFrameUpdate(batch, cacheResult, geometryResult, meshResult);
        lastChangedUpdate.set(update);
        long changed = changedBatches.incrementAndGet();
        if (batch.fullResyncRequested()) {
            fullResyncBatches.incrementAndGet();
        }
        if (shouldLog(changed, UPDATE_LOG_INTERVAL)) {
            MCVulkanRT.LOGGER.info(
                    "renderer update batch drained count={}, {}, encodedSections={}, removedMaterialSections={}, cachedSections={}, builtGeometrySections={}, removedGeometrySections={}, facesInBatch={}, builtMeshSections={}, removedMeshSections={}, trianglesInBatch={}",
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
                    meshResult.trianglesInBatch()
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

    public String summary() {
        return "drainedFrames=" + drainedFrames.get()
                + ", changedBatches=" + changedBatches.get()
                + ", fullResyncBatches=" + fullResyncBatches.get()
                + ", " + sectionMaterialCache.summary().asLogFragment()
                + ", " + sectionGeometryCache.summary().asLogFragment()
                + ", " + sectionMeshCache.summary().asLogFragment();
    }

    private static boolean shouldLog(long count, long interval) {
        return count <= INITIAL_VERBOSE_BATCHES || count % interval == 0;
    }
}
