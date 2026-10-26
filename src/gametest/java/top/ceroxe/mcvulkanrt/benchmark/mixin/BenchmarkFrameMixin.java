package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.benchmark.FrameProbe;

/** Test-only: includes rendering, presentation and the frame limiter in the sample boundary. */
@Mixin(Minecraft.class)
abstract class BenchmarkFrameMixin {
    @Inject(method = "runTick", at = @At("RETURN"))
    private void completedFrame(boolean advanceGameTime, CallbackInfo ci) { FrameProbe.frame(); }
}
