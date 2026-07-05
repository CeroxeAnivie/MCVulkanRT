package top.ceroxe.mcvulkanrt.diagnostics;

import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.VK10;

/**
 * 只验证 LWJGL Vulkan binding 是否暴露 RT 扩展符号。
 *
 * <p>这里不是硬件 capability 枚举：不创建 {@code VkInstance}，不枚举
 * physical device，也不和 Minecraft backend 争抢初始化时序。真正的硬件级探测
 * 必须等 renderer 获得明确的 Vulkan context 所有权之后再做。</p>
 */
public final class VulkanBindingProbe {
    private VulkanBindingProbe() {
    }

    public static Result capture() {
        return new Result(
                probeApiVersion10(),
                probeAccelerationStructureBinding(),
                probeRayTracingPipelineBinding()
        );
    }

    private static boolean probeApiVersion10() {
        try {
            return VK10.VK_API_VERSION_1_0 != 0;
        } catch (LinkageError | RuntimeException ex) {
            return false;
        }
    }

    private static boolean probeAccelerationStructureBinding() {
        try {
            String value = KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME;
            return value != null && !value.isBlank();
        } catch (LinkageError | RuntimeException ex) {
            return false;
        }
    }

    private static boolean probeRayTracingPipelineBinding() {
        try {
            String value = KHRRayTracingPipeline.VK_KHR_RAY_TRACING_PIPELINE_EXTENSION_NAME;
            return value != null && !value.isBlank();
        } catch (LinkageError | RuntimeException ex) {
            return false;
        }
    }

    public record Result(
            boolean api10Visible,
            boolean accelerationStructureBindingVisible,
            boolean rayTracingPipelineBindingVisible
    ) {
        public String summary() {
            return "vulkanBindings(api10=" + api10Visible
                    + ", accelerationStructure=" + accelerationStructureBindingVisible
                    + ", rayTracingPipeline=" + rayTracingPipelineBindingVisible + ")";
        }
    }
}
