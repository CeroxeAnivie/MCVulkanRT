package top.ceroxe.mcvulkanrt.benchmark.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.benchmark.CpuFrameTimeline;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlCommandEncoder")
abstract class BenchmarkFenceTimingMixin {
    private static final String AWAIT = "Lcom/mojang/blaze3d/opengl/GlCommandEncoder;awaitSubmit(JJ)Z";

    @Inject(method = "submit", at = @At(value = "INVOKE", target = AWAIT))
    private void beforeFence(CallbackInfo ci) { CpuFrameTimeline.mark(CpuFrameTimeline.Point.FENCE_START); }

    @Inject(method = "submit", at = @At(value = "INVOKE", target = AWAIT, shift = At.Shift.AFTER))
    private void afterFence(CallbackInfo ci) { CpuFrameTimeline.mark(CpuFrameTimeline.Point.FENCE_END); }
}
