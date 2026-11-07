package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.bridge.PlayerShadowPolicy;
import top.ceroxe.mcvulkanrt.bridge.RigidFeatureCapture;

@Mixin(BlockModelFeatureRenderer.class)
abstract class PlayerShadowBlockMixin {
    @WrapOperation(method = "buildGroup", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/BlockModelFeatureRenderer;putPartQuads(Lnet/minecraft/client/renderer/block/dispatch/BlockStateModelPart;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/QuadInstance;I[ILcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
    private void block(BlockStateModelPart part, PoseStack.Pose pose, QuadInstance quad, int tint, int[] layers, VertexConsumer builder,
            Operation<Void> original, @Local BlockModelFeatureRenderer.Submit node) {
        boolean previous = PlayerShadowPolicy.capture(node);
        RigidFeatureCapture.trackReceiverOnly(builder);
        try { original.call(part, pose, quad, tint, layers, builder); }
        finally { PlayerShadowPolicy.restoreCapture(previous); }
    }
}
