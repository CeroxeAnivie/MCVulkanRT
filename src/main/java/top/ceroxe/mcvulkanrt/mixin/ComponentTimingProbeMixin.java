package top.ceroxe.mcvulkanrt.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;

/** Observe benchmark boundaries without changing its movement, duration, world or class files. */
@Pseudo
@Mixin(targets="top.ceroxe.mcvulkanrt.benchmark.FrameProbe",remap=false)
abstract class ComponentTimingProbeMixin {
    @Inject(method="start(ZZ)V",at=@At("RETURN"),remap=false)
    private static void mcvulkanrt$begin(boolean enabled,boolean streaming,CallbackInfo ci){ComponentTiming.beginWindow(enabled,streaming);}
    @Inject(method="stop",at=@At("RETURN"),remap=false)
    private static void mcvulkanrt$end(CallbackInfoReturnable<Object> cir){
        if(!ComponentTiming.ENABLED)return;
        try{Object result=cir.getReturnValue();ComponentTiming.endWindow((Integer)result.getClass().getMethod("frames").invoke(result));}
        catch(ReflectiveOperationException failure){throw new IllegalStateException("Benchmark timing boundary",failure);}
    }
}
