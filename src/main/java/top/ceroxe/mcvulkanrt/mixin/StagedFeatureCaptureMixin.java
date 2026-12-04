package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.*;

@Mixin(StagedVertexBuffer.class)
abstract class StagedFeatureCaptureMixin {
    @Shadow private BufferBuilder lastVertexBuilder;
    @Unique private BufferBuilder mcvulkanrt$flushing;
    @Inject(method = "getVertexBuilder", at = @At("RETURN"))
    private void track(StagedVertexBuffer.Draw draw, CallbackInfoReturnable<VertexConsumer> cir) {
        RigidFeatureCapture.track(cir.getReturnValue(), ((FeatureDraw)draw).mcvulkanrt$renderType());
        top.ceroxe.mcvulkanrt.lighting.EquipmentLightCapture.track(cir.getReturnValue());
    }
    @Inject(method = "finishLastVertexBuilder", at = @At("HEAD"))
    private void flush(CallbackInfo ci) {
        mcvulkanrt$flushing=lastVertexBuilder;
        RigidFeatureCapture.flushing(mcvulkanrt$flushing);
        top.ceroxe.mcvulkanrt.lighting.EquipmentLightCapture.flushing(mcvulkanrt$flushing);
    }
    @Inject(method = "finishLastVertexBuilder", at = @At("RETURN"))
    private void flushed(CallbackInfo ci) {
        RigidFeatureCapture.flushed(mcvulkanrt$flushing);
        top.ceroxe.mcvulkanrt.lighting.EquipmentLightCapture.flushed(mcvulkanrt$flushing);mcvulkanrt$flushing=null;
    }

    @Inject(method = "upload", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/renderer/StagedVertexBuffer;finishLastVertexBuilder()V"))
    private void uploadSampledAnimations(CallbackInfo ci) { VisibleBlockAnimations.flush(); }
}
