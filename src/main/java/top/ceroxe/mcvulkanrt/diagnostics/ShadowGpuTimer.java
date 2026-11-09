package top.ceroxe.mcvulkanrt.diagnostics;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK10.*;

/** Opt-in timestamps around the unchanged fixed shadow dispatch. Never waits for queries. */
public final class ShadowGpuTimer implements AutoCloseable {
    private final VkDevice device;
    private final double period;
    private long pool;
    private boolean pending;
    public ShadowGpuTimer(VkDevice device){
        this.device=device;
        try(var stack=MemoryStack.stackPush()){
            var properties=VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(device.getPhysicalDevice(),properties);
            period=properties.limits().timestampPeriod();
            var info=VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(3);
            var handle=stack.mallocLong(1);
            if(period>0&&vkCreateQueryPool(device,info,null,handle)==VK_SUCCESS)pool=handle.get(0);
        }
    }
    public boolean begin(VkCommandBuffer command,MemoryStack stack){
        if(pool==0)return false;
        if(pending){
            var values=stack.callocLong(6);
            if(vkGetQueryPoolResults(device,pool,0,3,values,16,VK_QUERY_RESULT_64_BIT|VK_QUERY_RESULT_WITH_AVAILABILITY_BIT)!=VK_SUCCESS)return false;
            if(values.get(1)==0||values.get(3)==0||values.get(5)==0)return false;
            long dependency=values.get(2)-values.get(0),shade=values.get(4)-values.get(2);
            if(dependency>=0&&shade>=0&&dependency*period<2e9&&shade*period<2e9){
                ComponentTiming.addNanos("gpu.fixed.entryDependency",Math.round(dependency*period));
                ComponentTiming.addNanos("gpu.fixed.shade",Math.round(shade*period));
            }else ComponentTiming.count("gpu.fixed.invalidSamples",1);
            pending=false;
        }
        vkCmdResetQueryPool(command,pool,0,3);
        vkCmdWriteTimestamp(command,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,pool,0);
        vkCmdWriteTimestamp(command,KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,pool,1);
        return true;
    }
    public void end(VkCommandBuffer command){
        vkCmdWriteTimestamp(command,KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,pool,2);
        pending=true;
    }
    @Override public void close(){if(pool!=0){vkDestroyQueryPool(device,pool,null);pool=0;}}
}
