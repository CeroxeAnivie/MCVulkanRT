package top.ceroxe.mcvulkanrt.mixin;

import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import top.ceroxe.rt.renderer.rt.device.RtGpuBuffer;
import top.ceroxe.rt.renderer.rt.pipeline.RtRayTracingPipelineProperties;
import top.ceroxe.mcvulkanrt.diagnostics.ComponentTiming;
import top.ceroxe.mcvulkanrt.diagnostics.ShadowGpuTimer;

/** Optional timing only. Preserves the original single-dispatch shader and submission. */
@Mixin(targets="top.ceroxe.rt.renderer.rt.pipeline.GpuSceneRayTracingPipeline",remap=false)
abstract class RendererShadowTimingMixin {
    @Shadow @Final private VkDevice device;
    @Unique private ShadowGpuTimer mcvulkanrt$gpuTimer;
    @WrapOperation(method="recordTrace",at=@At(value="INVOKE",target="Ltop/ceroxe/rt/renderer/rt/pipeline/RtFrameDispatchCommands;recordTraceRays(Lorg/lwjgl/vulkan/VkCommandBuffer;Lorg/lwjgl/system/MemoryStack;JJJLtop/ceroxe/rt/renderer/rt/device/RtGpuBuffer;ILtop/ceroxe/rt/renderer/rt/pipeline/RtRayTracingPipelineProperties$ShaderBindingTableLayout;II)V"),require=1)
    private void mcvulkanrt$timeShadow(VkCommandBuffer command,MemoryStack stack,long layout,long pipeline,long set,
            RtGpuBuffer sbt,int offset,RtRayTracingPipelineProperties.ShaderBindingTableLayout table,int width,int height,Operation<Void> original) {
        if(ComponentTiming.ENABLED&&Boolean.getBoolean("mcvulkanrt.shadowGpuTiming")&&mcvulkanrt$gpuTimer==null)
            mcvulkanrt$gpuTimer=new ShadowGpuTimer(device);
        boolean timing=mcvulkanrt$gpuTimer!=null&&mcvulkanrt$gpuTimer.begin(command,stack);
        original.call(command,stack,layout,pipeline,set,sbt,offset,table,width,height);
        if(timing)mcvulkanrt$gpuTimer.end(command);
        ComponentTiming.count("api.shadow.traceInvocations",(long)width*height);
    }
    @Inject(method="close",at=@At("RETURN"),require=1)
    private void mcvulkanrt$closeTimer(CallbackInfo ci){
        if(mcvulkanrt$gpuTimer!=null){mcvulkanrt$gpuTimer.close();mcvulkanrt$gpuTimer=null;}
    }
}
