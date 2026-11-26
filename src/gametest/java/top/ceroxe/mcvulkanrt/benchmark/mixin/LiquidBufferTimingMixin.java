package top.ceroxe.mcvulkanrt.benchmark.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import com.mojang.blaze3d.buffers.GpuBuffer;
import top.ceroxe.mcvulkanrt.benchmark.LiquidPassTiming;

@Mixin(targets="net.minecraft.client.renderer.StagedVertexBuffer$GpuBufferPool")
abstract class LiquidBufferTimingMixin {
    @Inject(method="acquire",at=@At("HEAD"))
    private void begin(CallbackInfoReturnable<GpuBuffer> ci){LiquidPassTiming.begin("staged.acquire");}
    @Inject(method="acquire",at=@At("RETURN"))
    private void end(CallbackInfoReturnable<GpuBuffer> ci){LiquidPassTiming.end("staged.acquire");}
}
