package top.ceroxe.mcvulkanrt.renderer;

import top.ceroxe.mcvulkanrt.bridge.MinecraftBridge;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneDatabase;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionGeometryCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMaterialCache;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionMeshCache;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 管理 renderer 生命周期，但当前阶段不触碰 Minecraft render state。
 *
 * <p>未来 Vulkan RT backend 会持有 native handle、command queue、acceleration
 * structure 和 frame resource。这些资源从第一天起就必须有明确所有权，所以骨架阶段
 * 也使用显式状态机，而不是靠一堆 boolean 标记拼凑生命周期。</p>
 */
public final class RendererCore implements AutoCloseable {
    private final AtomicReference<RendererState> state = new AtomicReference<>(RendererState.NEW);
    private final SceneDatabase sceneDatabase = new SceneDatabase();
    private final RendererTelemetry telemetry = new RendererTelemetry(sceneDatabase);
    private final SectionMaterialCache sectionMaterialCache = new SectionMaterialCache();
    private final SectionGeometryCache sectionGeometryCache = new SectionGeometryCache();
    private final SectionMeshCache sectionMeshCache = new SectionMeshCache();
    private final RendererUpdateLoop updateLoop = new RendererUpdateLoop(
            sceneDatabase,
            sectionMaterialCache,
            sectionGeometryCache,
            sectionMeshCache
    );
    private volatile MinecraftBridge bridge;

    public void bootstrap(MinecraftBridge bridge) {
        Objects.requireNonNull(bridge, "bridge");
        if (!state.compareAndSet(RendererState.NEW, RendererState.DISCOVERY)) {
            throw new IllegalStateException("Renderer bootstrap called in state " + state.get());
        }
        this.bridge = bridge;
    }

    public void markClientEntrypointReady() {
        state.compareAndSet(RendererState.DISCOVERY, RendererState.READY_FOR_AUDIT);
    }

    public RendererState state() {
        return state.get();
    }

    public SceneDatabase sceneDatabase() {
        return sceneDatabase;
    }

    public RendererTelemetry telemetry() {
        return telemetry;
    }

    public RendererUpdateLoop updateLoop() {
        return updateLoop;
    }

    public SectionMaterialCache sectionMaterialCache() {
        return sectionMaterialCache;
    }

    public SectionGeometryCache sectionGeometryCache() {
        return sectionGeometryCache;
    }

    public SectionMeshCache sectionMeshCache() {
        return sectionMeshCache;
    }

    public void onObservedFrameStart(boolean tick) {
        telemetry.onFrameStart(tick);
    }

    public void onObservedFrameEnd() {
        telemetry.onFrameEnd();
        updateLoop.drainFrameUpdates();
    }

    public MinecraftBridge bridge() {
        MinecraftBridge current = bridge;
        if (current == null) {
            throw new IllegalStateException("Renderer bridge is not initialized");
        }
        return current;
    }

    @Override
    public void close() {
        state.set(RendererState.CLOSED);
        sceneDatabase.clear();
        bridge = null;
    }
}
