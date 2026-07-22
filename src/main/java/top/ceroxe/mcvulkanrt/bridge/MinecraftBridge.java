package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.bridge.runtime.MinecraftRendererBridge;
import top.ceroxe.mcvulkanrt.bridge.runtime.CompiledSectionFacts;
import top.ceroxe.mcvulkanrt.bridge.runtime.CompiledSectionTracker;
import top.ceroxe.mcvulkanrt.bridge.runtime.SceneAssetIdAllocator;
import top.ceroxe.mcvulkanrt.bridge.runtime.SceneDelta;
import top.ceroxe.mcvulkanrt.bridge.runtime.SceneDeltaAccumulator;
import top.ceroxe.mcvulkanrt.bridge.runtime.SectionAssetConversion;
import top.ceroxe.mcvulkanrt.diagnostics.RuntimeProbe;
import top.ceroxe.mcvulkanrt.renderer.api.RayTracingRenderer;
import top.ceroxe.mcvulkanrt.renderer.api.RayTracingRendererConfig;
import top.ceroxe.mcvulkanrt.renderer.api.RendererBootstrap;
import top.ceroxe.mcvulkanrt.renderer.api.SceneTransaction;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Minecraft/Fabric 与 renderer core 之间的稳定边界。
 *
 * <p>RT backend 不能直接长满 Minecraft 类依赖。世界提取必须收束在 bridge
 * 之后，这样后续即使替换脆弱的 Mixin hook 点，也不会污染 Vulkan memory、
 * queue、scene cache 等底层模块。</p>
 */
public final class MinecraftBridge {
    private final Path configDir;
    private final RuntimeProbe runtimeProbe;
    private final SceneDeltaAccumulator pendingScene = new SceneDeltaAccumulator();
    private final CompiledSectionTracker compiledSections =
            new CompiledSectionTracker(new SceneAssetIdAllocator());
    private MinecraftRendererBridge rendererBridge;

    public MinecraftBridge(Path configDir, RuntimeProbe runtimeProbe) {
        this.configDir = Objects.requireNonNull(configDir, "configDir");
        this.runtimeProbe = Objects.requireNonNull(runtimeProbe, "runtimeProbe");
        VanillaMaterialExtractor.install();
    }

    public Path configDir() {
        return configDir;
    }

    public RuntimeProbe runtimeProbe() {
        return runtimeProbe;
    }

    /**
     * Lazily opens the standalone Vulkan provider. Construction is intentionally deferred until a
     * real Minecraft frame/scene path needs it: the CFR frame lifecycle configures and acquires the
     * surface inside {@code Minecraft.renderFrame}, while provider probing is safe during client
     * bootstrap but native session creation is needless before that boundary.
     */
    public synchronized MinecraftRendererBridge rendererBridge() {
        if (rendererBridge == null) {
            RayTracingRenderer renderer = RendererBootstrap.open(
                    "vulkan-rt",
                    RayTracingRendererConfig.defaults()
            );
            rendererBridge = new MinecraftRendererBridge(renderer);
        }
        return rendererBridge;
    }

    /** Returns whether the provider owner has been opened without creating native resources. */
    public synchronized boolean rendererOpened() {
        return rendererBridge != null;
    }

    /** Queues immutable Minecraft facts; no renderer revision is consumed by this call. */
    public synchronized void observeSceneDelta(SceneDelta delta) {
        pendingScene.merge(Objects.requireNonNull(delta, "delta"));
    }

    /** Reserves the only generation that a scheduled Minecraft section compiler may publish. */
    public synchronized CompiledSectionTracker.Ticket requestSectionCompilation(
            int sectionX,
            int sectionY,
            int sectionZ
    ) {
        return compiledSections.request(sectionX, sectionY, sectionZ);
    }

    /**
     * Accepts one completed immutable section result without publishing a renderer revision.
     * Late/cancelled generations collapse to {@link CompiledSectionTracker.Outcome#STALE} and
     * cannot mutate the pending scene batch.
     */
    public synchronized CompiledSectionTracker.Outcome observeCompiledSection(
            CompiledSectionTracker.Ticket ticket,
            CompiledSectionFacts facts
    ) {
        CompiledSectionTracker.Admission admission = compiledSections.complete(ticket, facts);
        SceneDelta delta = SectionAssetConversion.delta(admission);
        if (delta.hasChanges()) {
            pendingScene.merge(delta);
        }
        return admission.outcome();
    }

    /**
     * Publishes the currently coalesced facts on the render-thread transaction boundary.
     *
     * @return the accepted revision, or {@code -1} when no provider has been opened and no facts
     *         were present
     */
    public synchronized long publishPendingScene() {
        if (!pendingScene.hasPendingChanges()) {
            return rendererBridge == null ? -1L : rendererBridge.snapshot().acceptedSceneRevision();
        }
        if (rendererBridge == null) {
            rendererBridge();
        }
        SceneDeltaAccumulator.PendingBatch pending = pendingScene.snapshotPending();
        long accepted = rendererBridge.apply(pending.delta());
        pendingScene.acknowledge(pending);
        return accepted;
    }

    /**
     * Publishes an empty reset generation for a new ClientLevel while preserving monotonic bridge
     * clocks. A world switch is not allowed to reuse revision zero: doing so would let an old async
     * section result masquerade as a new world's geometry.
     */
    public synchronized long resetRendererSceneIfOpened() {
        compiledSections.resetWorld();
        pendingScene.reset();
        if (rendererBridge == null) {
            return -1L;
        }
        // Reset is a real scene transaction, not a local bookkeeping operation. Keep the
        // immutable batch resident until the renderer accepts it; a rejected submission must be
        // retryable or an old world's asynchronous work can survive into the next world.
        SceneDeltaAccumulator.PendingBatch pending = pendingScene.snapshotPending();
        long accepted = rendererBridge.apply(pending.delta());
        pendingScene.acknowledge(pending);
        return accepted;
    }

    public synchronized void closeRenderer() {
        compiledSections.resetWorld();
        if (rendererBridge == null) {
            pendingScene.drain();
            return;
        }
        pendingScene.drain();
        rendererBridge.close();
        rendererBridge = null;
    }
}
