package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.bridge.material.VanillaMaterialExtractor;
import top.ceroxe.mcvulkanrt.diagnostics.RuntimeProbe;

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
}
