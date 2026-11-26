package top.ceroxe.mcvulkanrt.benchmark.mixin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;
import top.ceroxe.mcvulkanrt.benchmark.LiquidPassTiming;
@Mixin(value=LiquidMedia.class,remap=false)
abstract class LiquidPassTimingMixin {
    @Inject(method="beforeTranslucent",at=@At("HEAD")) private static void absorptionBegin(CallbackInfo ci){LiquidPassTiming.begin("absorption");}
    @Inject(method="beforeTranslucent",at=@At("RETURN")) private static void absorptionEnd(CallbackInfo ci){LiquidPassTiming.end("absorption");}
    @Inject(method="composite",at=@At("HEAD")) private static void surfaceBegin(CallbackInfo ci){LiquidPassTiming.begin("surface");}
    @Inject(method="composite",at=@At("RETURN")) private static void surfaceEnd(CallbackInfo ci){LiquidPassTiming.end("surface");}
}
