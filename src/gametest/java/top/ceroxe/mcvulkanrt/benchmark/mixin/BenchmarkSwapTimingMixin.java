package top.ceroxe.mcvulkanrt.benchmark.mixin;

import com.mojang.blaze3d.opengl.GlSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.benchmark.CpuFrameTimeline;

@Mixin(GlSurface.class)
abstract class BenchmarkSwapTimingMixin {
    private static final String SWAP = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V";

    @Inject(method = "present", at = @At(value = "INVOKE", target = SWAP))
    private void beforeSwap(CallbackInfo ci) { CpuFrameTimeline.mark(CpuFrameTimeline.Point.SWAP_START); }

    @Inject(method = "present", at = @At(value = "INVOKE", target = SWAP, shift = At.Shift.AFTER))
    private void afterSwap(CallbackInfo ci) { CpuFrameTimeline.mark(CpuFrameTimeline.Point.SWAP_END); }
}
