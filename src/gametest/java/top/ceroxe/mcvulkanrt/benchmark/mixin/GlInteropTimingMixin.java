package top.ceroxe.mcvulkanrt.benchmark.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.benchmark.CpuFrameTimeline;
import top.ceroxe.mcvulkanrt.benchmark.GlFrameTimeline;
import top.ceroxe.rt.renderer.api.LightingFrameLease;

@Mixin(targets="top.ceroxe.mcvulkanrt.bridge.LightingFrameCopy",remap=false)
abstract class GlInteropTimingMixin {
    private static final String COPY="copy(Ltop/ceroxe/rt/renderer/api/LightingFrameLease;IIIIIIII)V";
    @Inject(method=COPY,at=@At("HEAD"))
    private void identify(LightingFrameLease lease,int gain,int specular,int penumbra,int dielectric,int refinement,int indirect,int distance,int directRefinement,CallbackInfo ci){
        long sequence = lease.frame().sequence();
        CpuFrameTimeline.sequence(sequence);
        GlFrameTimeline.sequence(sequence);
    }
    @Inject(method=COPY,at=@At(value="INVOKE",target="Ltop/ceroxe/mcvulkanrt/bridge/LightingFrameCopy$Imported;waitReady(J)V"))
    private void beforeReady(CallbackInfo ci){GlFrameTimeline.mark(GlFrameTimeline.Point.BEFORE_READY);}
    @Inject(method=COPY,at=@At(value="INVOKE",target="Ltop/ceroxe/mcvulkanrt/bridge/LightingFrameCopy$Imported;waitReady(J)V",shift=At.Shift.AFTER))
    private void afterReady(CallbackInfo ci){GlFrameTimeline.mark(GlFrameTimeline.Point.AFTER_READY);}
    @Inject(method=COPY,at=@At("RETURN"))
    private void afterCopy(CallbackInfo ci){GlFrameTimeline.mark(GlFrameTimeline.Point.AFTER_COPY);}
}
