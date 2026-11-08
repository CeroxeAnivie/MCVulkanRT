package top.ceroxe.mcvulkanrt.mixin;

import java.util.HashMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.diagnostics.FrameTlasLifetime;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;

/** API5 only: every actual acceleration activation invalidates the lifetime certificate. */
@Mixin(targets="top.ceroxe.rt.renderer.backend.vulkan.VulkanSceneAcceleration",remap=false)
abstract class RendererSceneLifetimeMixin {
    @Shadow @Final private HashMap<Integer,?> activeInstances;
    @Unique private final FrameTlasLifetime.Epoch mcvulkanrt$blasEpoch = new FrameTlasLifetime.Epoch();
    @Unique private long mcvulkanrt$resolveStarted;

    @Inject(method="activate",at=@At("HEAD"),require=1)
    private void mcvulkanrt$invalidateNativeGeneration(CallbackInfo ci) {
        // Includes reset/BLAS replacement/removal, and conservatively transform-only activation.
        mcvulkanrt$blasEpoch.invalidate();
        ComponentTiming.count("api.frameTlas.accelerationActivations",1);
    }
    @Inject(method="close",at=@At("HEAD"),require=1)
    private void mcvulkanrt$closeNativeGeneration(CallbackInfo ci) {
        mcvulkanrt$blasEpoch.invalidate();
        ComponentTiming.count("api.frameTlas.ownerCloses",1);
    }
    @Inject(method="frameInstances",at=@At("HEAD"),require=1)
    private void mcvulkanrt$beginResolve(FramePrimitiveBatch batch,long revision,CallbackInfoReturnable<Object> cir) {
        mcvulkanrt$resolveStarted=ComponentTiming.start();
    }
    @Inject(method="frameInstances",at=@At("RETURN"),require=1)
    private void mcvulkanrt$resolved(FramePrimitiveBatch batch,long revision,CallbackInfoReturnable<Object> cir) {
        ComponentTiming.end("api.frameInstances.resolve",mcvulkanrt$resolveStarted);
        ComponentTiming.count("api.frameInstances.calls",1);
        ComponentTiming.count("api.frameInstances.persistentInstances",activeInstances.size());
        ComponentTiming.count("api.frameInstances.primitiveInstances",batch.size());
        // Target method is synchronized: certificate and true resolution share the owner monitor.
        FrameTlasLifetime.publish(mcvulkanrt$blasEpoch.capture(this,revision));
    }
}
