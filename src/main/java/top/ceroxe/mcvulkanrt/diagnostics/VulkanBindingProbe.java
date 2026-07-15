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
        SymbolProbe api10 = probeApiVersion10();
        SymbolProbe accelerationStructure = probeAccelerationStructureBinding();
        SymbolProbe rayTracingPipeline = probeRayTracingPipelineBinding();
        return new Result(
                api10.visible(),
                accelerationStructure.visible(),
                rayTracingPipeline.visible(),
                api10.status(),
                accelerationStructure.status(),
                rayTracingPipeline.status()
        );
    }

    private static SymbolProbe probeApiVersion10() {
        try {
            return SymbolProbe.visible(VK10.VK_API_VERSION_1_0 != 0, "VK10.VK_API_VERSION_1_0");
        } catch (LinkageError | RuntimeException ex) {
            return SymbolProbe.failed("VK10.VK_API_VERSION_1_0", ex);
        }
    }

    private static SymbolProbe probeAccelerationStructureBinding() {
        try {
            String value = KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME;
            return SymbolProbe.visible(
                    value != null && !value.isBlank(),
                    "KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME"
            );
        } catch (LinkageError | RuntimeException ex) {
            return SymbolProbe.failed(
                    "KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME",
                    ex
            );
        }
    }

    private static SymbolProbe probeRayTracingPipelineBinding() {
        try {
            String value = KHRRayTracingPipeline.VK_KHR_RAY_TRACING_PIPELINE_EXTENSION_NAME;
            return SymbolProbe.visible(
                    value != null && !value.isBlank(),
                    "KHRRayTracingPipeline.VK_KHR_RAY_TRACING_PIPELINE_EXTENSION_NAME"
            );
        } catch (LinkageError | RuntimeException ex) {
            return SymbolProbe.failed(
                    "KHRRayTracingPipeline.VK_KHR_RAY_TRACING_PIPELINE_EXTENSION_NAME",
                    ex
            );
        }
    }

    public record Result(
            boolean api10Visible,
            boolean accelerationStructureBindingVisible,
            boolean rayTracingPipelineBindingVisible,
            ProbeStatus api10Status,
            ProbeStatus accelerationStructureStatus,
            ProbeStatus rayTracingPipelineStatus
    ) {
        public Result(boolean api10Visible, boolean accelerationStructureBindingVisible, boolean rayTracingPipelineBindingVisible) {
            this(
                    api10Visible,
                    accelerationStructureBindingVisible,
                    rayTracingPipelineBindingVisible,
                    ProbeStatus.notVisibleWithoutFailure("VK10.VK_API_VERSION_1_0", api10Visible),
                    ProbeStatus.notVisibleWithoutFailure(
                            "KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME",
                            accelerationStructureBindingVisible
                    ),
                    ProbeStatus.notVisibleWithoutFailure(
                            "KHRRayTracingPipeline.VK_KHR_RAY_TRACING_PIPELINE_EXTENSION_NAME",
                            rayTracingPipelineBindingVisible
                    )
            );
        }

        public Result {
            api10Status = api10Status == null
                    ? ProbeStatus.notVisibleWithoutFailure("VK10.VK_API_VERSION_1_0", api10Visible)
                    : api10Status;
            accelerationStructureStatus = accelerationStructureStatus == null
                    ? ProbeStatus.notVisibleWithoutFailure(
                            "KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME",
                            accelerationStructureBindingVisible
                    )
                    : accelerationStructureStatus;
            rayTracingPipelineStatus = rayTracingPipelineStatus == null
                    ? ProbeStatus.notVisibleWithoutFailure(
                            "KHRRayTracingPipeline.VK_KHR_RAY_TRACING_PIPELINE_EXTENSION_NAME",
                            rayTracingPipelineBindingVisible
                    )
                    : rayTracingPipelineStatus;
        }

        public String summary() {
            return "vulkanBindings(api10=" + api10Visible
                    + ", accelerationStructure=" + accelerationStructureBindingVisible
                    + ", rayTracingPipeline=" + rayTracingPipelineBindingVisible
                    + ", api10Status=" + api10Status.asLogFragment()
                    + ", accelerationStructureStatus=" + accelerationStructureStatus.asLogFragment()
                    + ", rayTracingPipelineStatus=" + rayTracingPipelineStatus.asLogFragment() + ")";
        }
    }

    /**
     * Separates an absent symbol from a failed class link.  A false boolean is
     * useful for admission, but insufficient for an operator deciding whether
     * a missing LWJGL class, a bad native library, or an unsupported symbol is
     * the root cause.
     */
    public record ProbeStatus(String symbol, boolean visible, String failureClass, String failureMessage) {
        public ProbeStatus {
            symbol = symbol == null ? "" : symbol;
            failureClass = failureClass == null ? "" : failureClass;
            failureMessage = failureMessage == null ? "" : failureMessage;
        }

        private static ProbeStatus visible(String symbol) {
            return new ProbeStatus(symbol, true, "", "");
        }

        private static ProbeStatus notVisibleWithoutFailure(String symbol, boolean visible) {
            return new ProbeStatus(symbol, visible, "", "");
        }

        private static ProbeStatus failed(String symbol, Throwable failure) {
            return new ProbeStatus(symbol, false, failure.getClass().getName(),
                    failure.getMessage() == null ? "" : failure.getMessage());
        }

        public boolean failed() {
            return !failureClass.isBlank();
        }

        public String asLogFragment() {
            return failed()
                    ? symbol + ":failed=" + failureClass + ":" + failureMessage
                    : symbol + ":visible=" + visible;
        }
    }

    private record SymbolProbe(boolean visible, ProbeStatus status) {
        private static SymbolProbe visible(boolean visible, String symbol) {
            return new SymbolProbe(visible, ProbeStatus.notVisibleWithoutFailure(symbol, visible));
        }

        private static SymbolProbe failed(String symbol, Throwable failure) {
            return new SymbolProbe(false, ProbeStatus.failed(symbol, failure));
        }
    }
}
