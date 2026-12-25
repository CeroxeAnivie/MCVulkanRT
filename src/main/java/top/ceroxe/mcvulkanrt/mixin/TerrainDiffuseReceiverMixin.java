package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.joml.Vector4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.bridge.TerrainDiffuseReceiver;
import top.ceroxe.mcvulkanrt.bridge.WorldAtmosphere;

@Mixin(ChunkSectionsToRender.class)
abstract class TerrainDiffuseReceiverMixin {
    @WrapOperation(method="renderGroup", at=@At(value="INVOKE", target="Lcom/mojang/blaze3d/systems/CommandEncoder;createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/blaze3d/textures/GpuTextureView;Ljava/util/Optional;Lcom/mojang/blaze3d/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/blaze3d/systems/RenderPass;"))
    private RenderPass opaqueAttachment(CommandEncoder encoder, Supplier<String> label, GpuTextureView color, Optional<Vector4fc> clear,
            GpuTextureView depth, OptionalDouble clearDepth, Operation<RenderPass> draw, @Local(argsOnly=true) ChunkSectionLayerGroup group) {
        if (group == ChunkSectionLayerGroup.OPAQUE) {
            TerrainDiffuseReceiver.prepareDetail(encoder, color);
            if (TerrainDiffuseReceiver.needsMineralReceiver() || WorldAtmosphere.wantsTerrainAlbedo() || top.ceroxe.mcvulkanrt.bridge.TerrainBridge.writesDiffuseReceiver()
                    || top.ceroxe.mcvulkanrt.bridge.TerrainBridge.capturesVisibleSurface())
                return TerrainDiffuseReceiver.beginOpaque(encoder, label, color, clear, depth, clearDepth,
                        ((ChunkSectionsToRender)(Object)this).textureView());
        }
        return draw.call(encoder, label, color, clear, depth, clearDepth);
    }

    @WrapOperation(method="renderGroup", at=@At(value="INVOKE", target="Lcom/mojang/blaze3d/systems/RenderPass;setPipeline(Lcom/mojang/blaze3d/pipeline/RenderPipeline;)V"))
    private void receiverPipeline(RenderPass pass, RenderPipeline pipeline, Operation<Void> bind) {
        var selected=TerrainDiffuseReceiver.pipeline(pipeline);bind.call(pass,selected);TerrainDiffuseReceiver.bindDetail(pass,selected);
    }
}
