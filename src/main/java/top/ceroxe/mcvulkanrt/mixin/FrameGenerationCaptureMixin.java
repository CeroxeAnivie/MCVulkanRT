package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryProbe;
import top.ceroxe.mcvulkanrt.bridge.FrameGenerationInputs;

@Mixin(GameRenderer.class)
abstract class FrameGenerationCaptureMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void beginFrame(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
        if (FrameDeliveryProbe.available()) FrameGenerationInputs.begin();
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V"))
    private void captureWorldDepth(DeltaTracker delta, CallbackInfo ci) {
        if (!FrameDeliveryProbe.available()) return;
        GameRenderer renderer = (GameRenderer)(Object)this;
        FrameGenerationInputs.captureWorld(Minecraft.getInstance(), renderer.mainRenderTarget(),
                renderer.gameRenderState().levelRenderState.cameraRenderState);
    }

    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"))
    private void captureBeforeGui(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
        if (FrameDeliveryProbe.available()) FrameGenerationInputs.captureHudless(((GameRenderer)(Object)this).mainRenderTarget());
    }
}
