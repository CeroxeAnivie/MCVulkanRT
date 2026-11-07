package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.CustomFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.bridge.PlayerShadowPolicy;
import top.ceroxe.mcvulkanrt.bridge.RigidFeatureCapture;

@Mixin(CustomFeatureRenderer.class)
abstract class PlayerShadowCustomMixin {
    @WrapOperation(method = "buildGroup", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SubmitNodeCollector$CustomGeometryRenderer;render(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
    private void custom(SubmitNodeCollector.CustomGeometryRenderer renderer, PoseStack.Pose pose, VertexConsumer builder,
            Operation<Void> original, @Local CustomFeatureRenderer.Submit node) {
        boolean previous = PlayerShadowPolicy.capture(node);
        RigidFeatureCapture.trackReceiverOnly(builder);
        try { original.call(renderer, pose, builder); }
        finally { PlayerShadowPolicy.restoreCapture(previous); }
    }
}
