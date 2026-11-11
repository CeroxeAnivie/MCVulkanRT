package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.Coerce;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.diagnostics.FrameTlasLifetime;
import top.ceroxe.rt.renderer.api.FramePrimitiveBatch;
import top.ceroxe.rt.renderer.rt.acceleration.RtTlasBuildPlan;

/** Keeps exact resolution, count guard, dirty comparison, queue ownership and fast key reuse. */
@Mixin(targets="top.ceroxe.rt.renderer.backend.vulkan.VulkanFramePrimitiveResources",remap=false)
abstract class RendererFramePrimitiveLifetimeMixin {
    @Shadow private RtTlasBuildPlan pendingBuild;
    @Unique private FrameTlasLifetime.Certificate mcvulkanrt$sourceCertificate,mcvulkanrt$pendingCertificate;
    @Unique private long mcvulkanrt$incomingRevision,mcvulkanrt$prepareStarted;
    @Unique private boolean mcvulkanrt$commitHasPlan;

    @Inject(method="prepare",at=@At("HEAD"),require=1)
    private void mcvulkanrt$prepareStart(FramePrimitiveBatch batch,long revision,@Coerce Object scene,CallbackInfoReturnable<Object> cir) {
        FrameTlasLifetime.clear();mcvulkanrt$pendingCertificate=null;
        mcvulkanrt$incomingRevision=revision;mcvulkanrt$prepareStarted=ComponentTiming.start();
    }
    @ModifyExpressionValue(method="prepare",at=@At(value="INVOKE",target="Ltop/ceroxe/rt/renderer/backend/vulkan/VulkanFramePrimitiveResources$FrameKey;sceneRevision()J"),require=1)
    private long mcvulkanrt$certifiedRevision(long original) {
        if(original==mcvulkanrt$incomingRevision)return original;
        boolean same=FrameTlasLifetime.sameLiveGeneration(mcvulkanrt$sourceCertificate,FrameTlasLifetime.peek(),mcvulkanrt$incomingRevision);
        if(same)ComponentTiming.count("api.frameTlas.crossRevisionEligible",1);
        if(FrameTlasLifetime.ENABLED&&same){
            ComponentTiming.count("api.frameTlas.crossRevisionAllowed",1);
            return mcvulkanrt$incomingRevision;
        }
        ComponentTiming.count("api.frameTlas.crossRevisionRejected",1);
        return original;
    }
    @ModifyExpressionValue(method="prepare",at=@At(value="INVOKE",target="Ltop/ceroxe/rt/renderer/rt/acceleration/RtDeviceTlasBuilder$PersistentBuildLane;prepareBuild(Ljava/util/List;)Ltop/ceroxe/rt/renderer/rt/acceleration/RtTlasBuildPlan;"),require=1)
    private RtTlasBuildPlan mcvulkanrt$built(RtTlasBuildPlan plan){ComponentTiming.count("api.frameTlas.fullBuilds",1);return plan;}
    @ModifyExpressionValue(method="prepare",at=@At(value="INVOKE",target="Ltop/ceroxe/rt/renderer/rt/acceleration/RtDeviceTlasBuilder$PersistentBuildLane;prepareUpdate(Ltop/ceroxe/rt/renderer/rt/acceleration/RtAccelerationStructure;Ltop/ceroxe/rt/renderer/rt/acceleration/RtAccelerationStructure;Ljava/util/List;[I)Ltop/ceroxe/rt/renderer/rt/acceleration/RtTlasBuildPlan;"),require=1)
    private RtTlasBuildPlan mcvulkanrt$updated(RtTlasBuildPlan plan){ComponentTiming.count("api.frameTlas.updates",1);return plan;}
    @Inject(method="prepare",at=@At("RETURN"),require=1)
    private void mcvulkanrt$prepareEnd(CallbackInfoReturnable<Object> cir){
        var resolved=FrameTlasLifetime.take();
        if(pendingBuild!=null)mcvulkanrt$pendingCertificate=resolved;
        ComponentTiming.end("api.framePrimitives.prepare",mcvulkanrt$prepareStarted);
        ComponentTiming.count("api.framePrimitives.prepareCalls",1);
    }
    @Inject(method="commit",at=@At("HEAD"),require=1)
    private void mcvulkanrt$beforeCommit(CallbackInfo ci){mcvulkanrt$commitHasPlan=pendingBuild!=null;}
    @Inject(method="commit",at=@At("RETURN"),require=1)
    private void mcvulkanrt$afterCommit(CallbackInfo ci){
        if(mcvulkanrt$commitHasPlan){mcvulkanrt$sourceCertificate=mcvulkanrt$pendingCertificate;mcvulkanrt$pendingCertificate=null;}
    }
    @Inject(method="abort",at=@At("RETURN"),require=1)
    private void mcvulkanrt$abort(CallbackInfo ci){mcvulkanrt$pendingCertificate=null;}
    @Inject(method="close",at=@At("HEAD"),require=1)
    private void mcvulkanrt$close(CallbackInfo ci){mcvulkanrt$sourceCertificate=null;mcvulkanrt$pendingCertificate=null;}
}
