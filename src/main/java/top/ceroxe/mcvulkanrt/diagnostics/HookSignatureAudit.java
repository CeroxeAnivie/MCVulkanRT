package top.ceroxe.mcvulkanrt.diagnostics;

import java.util.List;

/**
 * 在 Loader 阶段对关键 hook 点做只读签名审计。
 *
 * <p>Mixin 本身会在目标缺失时阻止错误注入，但 renderer 工程需要更早、更可读的
 * 诊断信息。这里使用 {@code Class.forName(..., false, ...)}，只链接类型、不初始化
 * Minecraft renderer 或 Vulkan backend，避免把审计动作变成真实启动副作用。</p>
 */
public final class HookSignatureAudit {
    private static final List<TargetMethod> TARGETS = List.of(
            TargetMethod.of(
                    "frame lifecycle",
                    "net.minecraft.client.Minecraft",
                    "renderFrame",
                    "void",
                    "boolean"
            ),
            TargetMethod.of(
                    "game renderer level lifecycle",
                    "net.minecraft.client.renderer.GameRenderer",
                    "renderLevel",
                    "void",
                    "net.minecraft.client.DeltaTracker"
            ),
            TargetMethod.of(
                    "level renderer main pass",
                    "net.minecraft.client.renderer.LevelRenderer",
                    "render",
                    "void",
                    "com.mojang.blaze3d.resource.GraphicsResourceAllocator",
                    "net.minecraft.client.DeltaTracker",
                    "boolean",
                    "net.minecraft.client.renderer.state.level.CameraRenderState",
                    "org.joml.Matrix4fc",
                    "com.mojang.blaze3d.buffers.GpuBufferSlice",
                    "org.joml.Vector4f",
                    "boolean"
            ),
            TargetMethod.of(
                    "section dirty with neighbors",
                    "net.minecraft.client.multiplayer.ClientLevel",
                    "setSectionDirtyWithNeighbors",
                    "void",
                    "int",
                    "int",
                    "int"
            ),
            TargetMethod.of(
                    "section dirty range",
                    "net.minecraft.client.multiplayer.ClientLevel",
                    "setSectionRangeDirty",
                    "void",
                    "int",
                    "int",
                    "int",
                    "int",
                    "int",
                    "int"
            ),
            TargetMethod.of(
                    "chunk unload",
                    "net.minecraft.client.multiplayer.ClientChunkCache",
                    "drop",
                    "void",
                    "net.minecraft.world.level.ChunkPos"
            ),
            TargetMethod.of(
                    "block mutation",
                    "net.minecraft.world.level.chunk.LevelChunk",
                    "setBlockState",
                    "net.minecraft.world.level.block.state.BlockState",
                    "net.minecraft.core.BlockPos",
                    "net.minecraft.world.level.block.state.BlockState",
                    "int"
            ),
            TargetMethod.of(
                    "chunk packet replacement",
                    "net.minecraft.world.level.chunk.LevelChunk",
                    "replaceWithPacketData",
                    "void",
                    "net.minecraft.network.FriendlyByteBuf",
                    "java.util.Map",
                    "java.util.function.Consumer"
            )
    );

    private HookSignatureAudit() {
    }

    public static HookSignatureReport capture() {
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader == null) {
            contextLoader = HookSignatureAudit.class.getClassLoader();
        }
        ClassLoader loader = contextLoader;

        return new HookSignatureReport(TARGETS.stream()
                .map(target -> target.audit(loader))
                .toList());
    }
}
