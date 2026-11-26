package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe;

@Mixin(Minecraft.class)
abstract class FramePacingMixin {
    @Inject(method = "run", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;pollEvents()V"))
    private void beforeInput(CallbackInfo ci) {
        if (FrameDeliveryProbe.FG_REQUESTED) FrameDeliveryProbe.beforeInput();
    }

    @Inject(method = "renderFrame", at = @At("HEAD"))
    private void beforeRender(boolean advanceGameTime, CallbackInfo ci) {
        if (FrameDeliveryProbe.FG_REQUESTED) FrameDeliveryProbe.beforeRender();
    }
}
