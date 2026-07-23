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
                    "Minecraft Vulkan logical device create boundary",
                    "com.mojang.blaze3d.vulkan.VulkanBackend",
                    "createDevice",
                    "org.lwjgl.vulkan.VkDevice",
                    "java.util.Collection",
                    "com.mojang.blaze3d.vulkan.VulkanPhysicalDevice",
                    "java.util.Set"
            ),
            TargetMethod.of(
                    "Minecraft Vulkan VMA create boundary",
                    "com.mojang.blaze3d.vulkan.VulkanBackend",
                    "createVma",
                    "long",
                    "org.lwjgl.vulkan.VkDevice"
            ),
            TargetMethod.of(
                    "frame lifecycle",
                    "net.minecraft.client.Minecraft",
                    "renderFrame",
                    "void",
                    "boolean"
            ),
            TargetMethod.of(
                    "resource reload lifecycle",
                    "net.minecraft.client.Minecraft",
                    "reloadResourcePacks",
                    "java.util.concurrent.CompletableFuture",
                    "boolean",
                    "net.minecraft.client.GameLoadCookie"
            ),
            TargetMethod.of(
                    "client world install lifecycle",
                    "net.minecraft.client.Minecraft",
                    "setLevel",
                    "void",
                    "net.minecraft.client.multiplayer.ClientLevel"
            ),
            TargetMethod.of(
                    "client disconnect lifecycle",
                    "net.minecraft.client.Minecraft",
                    "disconnect",
                    "void",
                    "net.minecraft.client.gui.screens.Screen",
                    "boolean",
                    "boolean"
            ),
            TargetMethod.of(
                    "client level clear lifecycle",
                    "net.minecraft.client.Minecraft",
                    "clearClientLevel",
                    "void",
                    "net.minecraft.client.gui.screens.Screen"
            ),
            TargetMethod.of(
                    "client shutdown lifecycle",
                    "net.minecraft.client.Minecraft",
                    "close",
                    "void"
            ),
            TargetMethod.of(
                    "texture animation tick",
                    "net.minecraft.client.Minecraft",
                    "runTick",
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
                    "level extractor sky fallback",
                    "net.minecraft.client.renderer.extract.LevelExtractor",
                    "extract",
                    "void",
                    "net.minecraft.client.DeltaTracker",
                    "net.minecraft.client.Camera",
                    "float"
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
                    "terrain upload bootstrap boundary",
                    "net.minecraft.client.renderer.chunk.SectionRenderDispatcher",
                    "uploadTerrainBuffersToGpu",
                    "void"
            ),
            TargetMethod.of(
                    "occlusion bootstrap boundary",
                    "net.minecraft.client.renderer.SectionOcclusionGraph",
                    "update",
                    "void",
                    "net.minecraft.client.renderer.state.level.CameraRenderState",
                    "int",
                    "net.minecraft.client.renderer.state.level.ChunkLoadingRenderState"
            ),
            TargetMethod.of(
                    "level renderer feature submission boundary",
                    "net.minecraft.client.renderer.LevelRenderer",
                    "submitFeatures",
                    "void",
                    "net.minecraft.client.renderer.state.level.LevelRenderState",
                    "net.minecraft.client.renderer.SubmitNodeCollector",
                    "boolean"
            ),
            TargetMethod.of(
                    "level renderer entity submit",
                    "net.minecraft.client.renderer.LevelRenderer",
                    "submitEntities",
                    "void",
                    "com.mojang.blaze3d.vertex.PoseStack",
                    "net.minecraft.client.renderer.state.level.LevelRenderState",
                    "net.minecraft.client.renderer.SubmitNodeCollector"
            ),
            TargetMethod.of(
                    "level renderer block entity submit",
                    "net.minecraft.client.renderer.LevelRenderer",
                    "submitBlockEntities",
                    "void",
                    "com.mojang.blaze3d.vertex.PoseStack",
                    "net.minecraft.client.renderer.state.level.LevelRenderState",
                    "net.minecraft.client.renderer.SubmitNodeCollector"
            ),
            TargetMethod.of(
                    "block entity dispatcher extract",
                    "net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher",
                    "tryExtractRenderState",
                    "net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState",
                    "net.minecraft.world.level.block.entity.BlockEntity",
                    "float",
                    "net.minecraft.client.renderer.feature.ModelFeatureRenderer$CrumblingOverlay",
                    "boolean"
            ),
            TargetMethod.of(
                    "block entity dispatcher submit",
                    "net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher",
                    "submit",
                    "void",
                    "net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState",
                    "com.mojang.blaze3d.vertex.PoseStack",
                    "net.minecraft.client.renderer.SubmitNodeCollector",
                    "net.minecraft.client.renderer.state.level.CameraRenderState"
            ),
            TargetMethod.of(
                    "model submit collection",
                    "net.minecraft.client.renderer.SubmitNodeCollection",
                    "submitModel",
                    "void",
                    "net.minecraft.client.model.Model",
                    "java.lang.Object",
                    "com.mojang.blaze3d.vertex.PoseStack",
                    "net.minecraft.client.renderer.rendertype.RenderType",
                    "int",
                    "int",
                    "int",
                    "net.minecraft.client.renderer.texture.TextureAtlasSprite",
                    "int",
                    "net.minecraft.client.renderer.feature.ModelFeatureRenderer$CrumblingOverlay"
            ),
            TargetMethod.of(
                    "particle engine extract",
                    "net.minecraft.client.particle.ParticleEngine",
                    "extract",
                    "void",
                    "net.minecraft.client.renderer.state.level.ParticlesRenderState",
                    "net.minecraft.client.renderer.culling.Frustum",
                    "net.minecraft.client.Camera",
                    "float"
            ),
            TargetMethod.of(
                    "quad particle state append",
                    "net.minecraft.client.renderer.state.level.QuadParticleRenderState",
                    "add",
                    "void",
                    "net.minecraft.client.particle.SingleQuadParticle$Layer",
                    "float",
                    "float",
                    "float",
                    "float",
                    "float",
                    "float",
                    "float",
                    "float",
                    "float",
                    "float",
                    "float",
                    "float",
                    "int",
                    "int"
            ),
            TargetMethod.of(
                    "entity dispatcher extract",
                    "net.minecraft.client.renderer.entity.EntityRenderDispatcher",
                    "extractEntity",
                    "net.minecraft.client.renderer.entity.state.EntityRenderState",
                    "net.minecraft.world.entity.Entity",
                    "float"
            ),
            TargetMethod.of(
                    "entity dispatcher submit",
                    "net.minecraft.client.renderer.entity.EntityRenderDispatcher",
                    "submit",
                    "void",
                    "net.minecraft.client.renderer.entity.state.EntityRenderState",
                    "net.minecraft.client.renderer.state.level.CameraRenderState",
                    "double",
                    "double",
                    "double",
                    "com.mojang.blaze3d.vertex.PoseStack",
                    "net.minecraft.client.renderer.SubmitNodeCollector"
            ),
            TargetMethod.of(
                    "dropped item extract",
                    "net.minecraft.client.renderer.entity.ItemEntityRenderer",
                    "extractRenderState",
                    "void",
                    "net.minecraft.world.entity.item.ItemEntity",
                    "net.minecraft.client.renderer.entity.state.ItemEntityRenderState",
                    "float"
            ),
            TargetMethod.of(
                    "dropped item submit",
                    "net.minecraft.client.renderer.entity.ItemEntityRenderer",
                    "submit",
                    "void",
                    "net.minecraft.client.renderer.entity.state.ItemEntityRenderState",
                    "com.mojang.blaze3d.vertex.PoseStack",
                    "net.minecraft.client.renderer.SubmitNodeCollector",
                    "net.minecraft.client.renderer.state.level.CameraRenderState"
            ),
            TargetMethod.of(
                    "beacon beam extract",
                    "net.minecraft.client.renderer.blockentity.BeaconRenderer",
                    "extract",
                    "void",
                    "net.minecraft.world.level.block.entity.BlockEntity",
                    "net.minecraft.client.renderer.blockentity.state.BeaconRenderState",
                    "float",
                    "net.minecraft.world.phys.Vec3"
            ),
            TargetMethod.of(
                    "beacon submit",
                    "net.minecraft.client.renderer.blockentity.BeaconRenderer",
                    "submit",
                    "void",
                    "net.minecraft.client.renderer.blockentity.state.BeaconRenderState",
                    "com.mojang.blaze3d.vertex.PoseStack",
                    "net.minecraft.client.renderer.SubmitNodeCollector",
                    "net.minecraft.client.renderer.state.level.CameraRenderState"
            ),
            TargetMethod.of(
                    "dragon extract",
                    "net.minecraft.client.renderer.entity.EnderDragonRenderer",
                    "extractRenderState",
                    "void",
                    "net.minecraft.world.entity.boss.enderdragon.EnderDragon",
                    "net.minecraft.client.renderer.entity.state.EnderDragonRenderState",
                    "float"
            ),
            TargetMethod.of(
                    "dragon crystal beam submit",
                    "net.minecraft.client.renderer.entity.EnderDragonRenderer",
                    "submitCrystalBeams",
                    "void",
                    "float",
                    "float",
                    "float",
                    "float",
                    "com.mojang.blaze3d.vertex.PoseStack",
                    "net.minecraft.client.renderer.SubmitNodeCollector",
                    "int"
            ),
            TargetMethod.of(
                    "sky extract",
                    "net.minecraft.client.renderer.SkyRenderer",
                    "extractRenderState",
                    "void",
                    "net.minecraft.client.multiplayer.ClientLevel",
                    "float",
                    "net.minecraft.client.Camera",
                    "net.minecraft.client.renderer.state.level.SkyRenderState"
            ),
            TargetMethod.of(
                    "sky sun moon stars submit",
                    "net.minecraft.client.renderer.SkyRenderer",
                    "renderSunMoonAndStars",
                    "void",
                    "com.mojang.blaze3d.vertex.PoseStack",
                    "float",
                    "float",
                    "float",
                    "net.minecraft.world.level.MoonPhase",
                    "float",
                    "float"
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
                    "client block mutation authority",
                    "net.minecraft.client.multiplayer.ClientLevel",
                    "setBlock",
                    "boolean",
                    "net.minecraft.core.BlockPos",
                    "net.minecraft.world.level.block.state.BlockState",
                    "int",
                    "int"
            ),
            TargetMethod.of(
                    "server verified block mutation authority",
                    "net.minecraft.client.multiplayer.ClientLevel",
                    "setServerVerifiedBlockState",
                    "void",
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
            ),
            TargetMethod.of(
                    "section compiler oracle owner boundary",
                    "net.minecraft.client.renderer.block.ModelBlockRenderer",
                    "tesselateBlock",
                    "void",
                    "net.minecraft.client.renderer.block.BlockQuadOutput",
                    "float",
                    "float",
                    "float",
                    "net.minecraft.client.renderer.block.BlockAndTintGetter",
                    "net.minecraft.core.BlockPos",
                    "net.minecraft.world.level.block.state.BlockState",
                    "net.minecraft.client.renderer.block.dispatch.BlockStateModel",
                    "long"
            ),
            TargetMethod.of(
                    "section compiler oracle fluid boundary",
                    "net.minecraft.client.renderer.block.FluidRenderer",
                    "tesselate",
                    "void",
                    "net.minecraft.client.renderer.block.BlockAndTintGetter",
                    "net.minecraft.core.BlockPos",
                    "net.minecraft.client.renderer.block.FluidRenderer$Output",
                    "net.minecraft.world.level.block.state.BlockState",
                    "net.minecraft.world.level.material.FluidState"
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
