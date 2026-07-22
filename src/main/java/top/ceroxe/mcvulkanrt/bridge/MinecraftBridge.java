package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.bridge.runtime.MinecraftRendererBridge;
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

    /**
     * Publishes an empty reset generation for a new ClientLevel while preserving monotonic bridge
     * clocks. A world switch is not allowed to reuse revision zero: doing so would let an old async
     * section result masquerade as a new world's geometry.
     */
    public synchronized long resetRendererSceneIfOpened() {
        return rendererBridge == null
                ? -1L
                : rendererBridge.resetScene();
    }

    public synchronized void closeRenderer() {
        if (rendererBridge == null) {
            return;
        }
        rendererBridge.close();
        rendererBridge = null;
    }
}
