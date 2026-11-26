package top.ceroxe.mcvulkanrt.benchmark.mixin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPass;
import top.ceroxe.mcvulkanrt.benchmark.LiquidPassTiming;
@Mixin(value=RenderPass.class,remap=false)
abstract class LiquidDrawTimingMixin {
    @Unique private String mcvulkanrt$pipeline="unknown";
    @Inject(method="setPipeline",at=@At("HEAD")) private void pipeline(RenderPipeline p,CallbackInfo ci){if(LiquidPassTiming.ENABLED)mcvulkanrt$pipeline=p.getLocation().toString();}
    @Inject(method={"drawIndexed","drawMultipleIndexed","multiDrawIndexed","drawIndexedIndirect"},at=@At("HEAD")) private void beginIndexed(CallbackInfo ci){LiquidPassTiming.begin(mcvulkanrt$pipeline);}
    @Inject(method={"drawIndexed","drawMultipleIndexed","multiDrawIndexed","drawIndexedIndirect"},at=@At("RETURN")) private void endIndexed(CallbackInfo ci){LiquidPassTiming.end(mcvulkanrt$pipeline);}
    @Inject(method={"draw","multiDraw","drawIndirect"},at=@At("HEAD")) private void beginDraw(CallbackInfo ci){LiquidPassTiming.begin(mcvulkanrt$pipeline);}
    @Inject(method={"draw","multiDraw","drawIndirect"},at=@At("RETURN")) private void endDraw(CallbackInfo ci){LiquidPassTiming.end(mcvulkanrt$pipeline);}
}
