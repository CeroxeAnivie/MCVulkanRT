package top.ceroxe.mcvulkanrt.benchmark.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import top.ceroxe.mcvulkanrt.benchmark.ShadowPathComparison;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.ShadowPresenter;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.benchmark.SampledGlPassTimer;

/** Test mod only: sparse asynchronous timestamps; no query waits or pixel readback. */
@Mixin(value=ShadowPresenter.class,remap=false)
abstract class BenchmarkShadowPassTimingMixin {
    @Unique private static final boolean ENABLED=ComponentTiming.ENABLED&&Boolean.getBoolean("mcvulkanrt.glShadowPassTiming");
    @Unique private SampledGlPassTimer[] mcvulkanrt$reconstructionTimer=new SampledGlPassTimer[2];
    @Unique private SampledGlPassTimer[] mcvulkanrt$compositeTimer=new SampledGlPassTimer[2];

    @Redirect(method="composite",at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/RenderPass;setPipeline(Lcom/mojang/blaze3d/pipeline/RenderPipeline;)V",ordinal=0))
    private void mcvulkanrt$comparisonPipeline(RenderPass pass,RenderPipeline pipeline){
        pass.setPipeline(ShadowPathComparison.pipeline(pipeline));
    }

    @Inject(method="composite",at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/RenderPass;draw(IIII)V",ordinal=0,shift=At.Shift.BEFORE))
    private void mcvulkanrt$beforeReconstruction(CallbackInfoReturnable<Boolean> ci){
        if(!ENABLED)return;
        int variant=ShadowPathComparison.variant();
        if(mcvulkanrt$reconstructionTimer[variant]==null)mcvulkanrt$reconstructionTimer[variant]=new SampledGlPassTimer("gpu.gl.shadowReconstruction"+ShadowPathComparison.suffix());
        mcvulkanrt$reconstructionTimer[variant].begin();
    }
    @Inject(method="composite",at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/RenderPass;draw(IIII)V",ordinal=0,shift=At.Shift.AFTER))
    private void mcvulkanrt$afterReconstruction(CallbackInfoReturnable<Boolean> ci){
        if(ENABLED)mcvulkanrt$reconstructionTimer[ShadowPathComparison.variant()].end();
    }
    @Inject(method="drawLighting",at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/RenderPass;draw(IIII)V",shift=At.Shift.BEFORE))
    private void mcvulkanrt$beforeComposite(CallbackInfo ci){
        if(!ENABLED)return;
        int variant=ShadowPathComparison.variant();
        if(mcvulkanrt$compositeTimer[variant]==null)mcvulkanrt$compositeTimer[variant]=new SampledGlPassTimer("gpu.gl.shadowComposite"+ShadowPathComparison.suffix());
        mcvulkanrt$compositeTimer[variant].begin();
    }
    @Inject(method="drawLighting",at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/systems/RenderPass;draw(IIII)V",shift=At.Shift.AFTER))
    private void mcvulkanrt$afterComposite(CallbackInfo ci){
        top.ceroxe.mcvulkanrt.benchmark.GlFrameTimeline.mark(top.ceroxe.mcvulkanrt.benchmark.GlFrameTimeline.Point.AFTER_DRAW);
        if(ENABLED)mcvulkanrt$compositeTimer[ShadowPathComparison.variant()].end();
    }
    @Inject(method="close",at=@At("HEAD"))
    private void mcvulkanrt$closeTimers(CallbackInfo ci){
        top.ceroxe.mcvulkanrt.benchmark.GlFrameTimeline.close();
        for(int i=0;i<2;i++)if(mcvulkanrt$reconstructionTimer[i]!=null){mcvulkanrt$reconstructionTimer[i].close();mcvulkanrt$reconstructionTimer[i]=null;}
        for(int i=0;i<2;i++)if(mcvulkanrt$compositeTimer[i]!=null){mcvulkanrt$compositeTimer[i].close();mcvulkanrt$compositeTimer[i]=null;}
    }

}
