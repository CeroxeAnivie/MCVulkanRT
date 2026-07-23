package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.renderer.orchestration.takeover.MinecraftRenderFrameTiming;

/** Feeds Minecraft's exact CFR outer-frame boundary into the diagnostic clock. */
@Mixin(value = Minecraft.class, remap = false)
public abstract class MinecraftFrameTimingMixin {
    @Inject(method = "renderFrame(Z)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$beginOuterFrame(boolean advanceGameTime, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.beginFrame();
    }

    @Inject(method = "renderFrame(Z)V", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$completeOuterFrame(boolean advanceGameTime, CallbackInfo callbackInfo) {
        MinecraftRenderFrameTiming.endFrame();
    }
}
