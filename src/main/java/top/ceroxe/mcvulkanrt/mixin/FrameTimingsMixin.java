package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.FrameTimings;

@Mixin(Minecraft.class)
abstract class FrameTimingsMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void costFrameBegin(boolean advanceGameTime, CallbackInfo ci) {
        if(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.AVAILABLE)
            top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.beginFrame();
    }
    @Inject(method = "runTick", at = @At("RETURN"))
    private void frameCompleted(boolean advanceGameTime, CallbackInfo ci) {
        if(top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.AVAILABLE)
            top.ceroxe.mcvulkanrt.diagnostics.RenderCosts.endFrame();
        if (Minecraft.getInstance().level == null) FrameTimings.reset();
        else FrameTimings.completed();
    }
}
