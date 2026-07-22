package top.ceroxe.mcvulkanrt.renderer.rt.pipeline;

import org.lwjgl.util.shaderc.Shaderc;

import java.util.LinkedHashMap;
import java.util.Map;

/** Compiles every generic GPUScene RT stage without creating Vulkan objects. */
public final class VulkanGpuSceneShaderSelfTest {
    private VulkanGpuSceneShaderSelfTest() {
    }

    public static void main(String[] arguments) {
        Map<String, Integer> stages = new LinkedHashMap<>();
        stages.put("gpuscene.rgen", Shaderc.shaderc_raygen_shader);
        stages.put("gpuscene.rmiss", Shaderc.shaderc_miss_shader);
        stages.put("gpuscene.rchit", Shaderc.shaderc_closesthit_shader);
        stages.put("gpuscene.rahit", Shaderc.shaderc_anyhit_shader);
        long totalBytes = 0L;
        for (Map.Entry<String, Integer> stage : stages.entrySet()) {
            byte[] spirv = RtShaderModuleCompiler.compileForDiagnosticVerification(
                    "assets/mcvulkanrt/shaders/gpuscene/" + stage.getKey(), stage.getValue()
            );
            require(spirv.length > 20 && (spirv.length & 3) == 0,
                    stage.getKey() + " did not produce aligned SPIR-V");
            totalBytes += spirv.length;
        }
        System.out.println("VulkanGpuSceneShaderSelfTest passed: stages=" + stages.size()
                + ", spirvBytes=" + totalBytes);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
