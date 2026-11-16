package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.CombinedStressBenchmark;

/** One uninterrupted timing boundary, including chunk work, rendering, presentation and limiting. */
@Mixin(Minecraft.class)
abstract class CombinedStressFrameMixin {
    @Inject(method="runTick", at=@At("HEAD"))
    private void stressCamera(boolean advanceGameTime, CallbackInfo ci) {
        CombinedStressBenchmark.beforeFrame(Minecraft.getInstance());
    }
    @Inject(method="runTick", at=@At("RETURN"))
    private void stressFrame(boolean advanceGameTime, CallbackInfo ci) {
        CombinedStressBenchmark.afterFrame(Minecraft.getInstance());
    }
}
