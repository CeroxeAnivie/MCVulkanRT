package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkRayTracingPipelineCreateInfoKHR;
import org.lwjgl.vulkan.VkRayTracingShaderGroupCreateInfoKHR;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Minimal ray tracing pipeline bootstrap.
 *
 * <p>This is deliberately descriptor-free: it proves that the selected device can
 * compile/load RT shaders, create a KHR ray tracing pipeline, extract shader
 * group handles, and upload a correctly aligned SBT. The output image, TLAS
 * descriptor binding, and trace dispatch are separate responsibilities.</p>
 */
final class RtRayTracingPipeline implements AutoCloseable {
    private static final int RAYGEN_STAGE = 0;
    private static final int MISS_STAGE = 1;
    private static final int CLOSEST_HIT_STAGE = 2;
    private static final int RAYGEN_GROUPS = 1;
    private static final int MISS_GROUPS = 1;
    private static final int HIT_GROUPS = 1;
    private static final int CALLABLE_GROUPS = 0;
    private static final int GROUP_COUNT = RAYGEN_GROUPS + MISS_GROUPS + HIT_GROUPS + CALLABLE_GROUPS;
    private static final int MAX_UPDATE_BUFFER_BYTES = 65_536;

    private final VkDevice device;
    private final long pipelineLayout;
    private final long pipeline;
    private final RtGpuBuffer shaderBindingTableBuffer;
    private final RtRayTracingPipelineProperties.ShaderBindingTableLayout shaderBindingTableLayout;
    private final int recursionDepth;
    private boolean closed;

    private RtRayTracingPipeline(
            VkDevice device,
            long pipelineLayout,
            long pipeline,
            RtGpuBuffer shaderBindingTableBuffer,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout shaderBindingTableLayout,
            int recursionDepth
    ) {
        this.device = Objects.requireNonNull(device, "device");
        this.pipelineLayout = pipelineLayout;
        this.pipeline = pipeline;
        this.shaderBindingTableBuffer = Objects.requireNonNull(shaderBindingTableBuffer, "shaderBindingTableBuffer");
        this.shaderBindingTableLayout = Objects.requireNonNull(shaderBindingTableLayout, "shaderBindingTableLayout");
        this.recursionDepth = recursionDepth;
    }

    static RtRayTracingPipeline create(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            RtRayTracingPipelineProperties properties
    ) {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(commandContext, "commandContext");
        Objects.requireNonNull(properties, "properties");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            long raygenModule = 0L;
            long missModule = 0L;
            long closestHitModule = 0L;
            long pipelineLayout = 0L;
            long pipeline = 0L;
            RtGpuBuffer sbtBuffer = null;
            try {
                raygenModule = createShaderModule(
                        stack,
                        device,
                        compileShader("assets/mcvulkanrt/shaders/bootstrap.rgen", Shaderc.shaderc_raygen_shader)
                );
                missModule = createShaderModule(
                        stack,
                        device,
                        compileShader("assets/mcvulkanrt/shaders/bootstrap.rmiss", Shaderc.shaderc_miss_shader)
                );
                closestHitModule = createShaderModule(
                        stack,
                        device,
                        compileShader("assets/mcvulkanrt/shaders/bootstrap.rchit", Shaderc.shaderc_closesthit_shader)
                );
                pipelineLayout = createEmptyPipelineLayout(stack, device);
                pipeline = createPipeline(stack, device, pipelineLayout, raygenModule, missModule, closestHitModule);

                byte[] shaderGroupHandles = queryShaderGroupHandles(properties, device, pipeline);
                RtRayTracingPipelineProperties.ShaderBindingTableData shaderBindingTable =
                        properties.packShaderGroupHandles(
                                shaderGroupHandles,
                                RAYGEN_GROUPS,
                                MISS_GROUPS,
                                HIT_GROUPS,
                                CALLABLE_GROUPS
                        );
                sbtBuffer = createShaderBindingTableBuffer(
                        device,
                        allocator,
                        commandContext,
                        shaderBindingTable.bytes()
                );

                RtRayTracingPipeline result = new RtRayTracingPipeline(
                        device,
                        pipelineLayout,
                        pipeline,
                        sbtBuffer,
                        shaderBindingTable.layout(),
                        1
                );
                pipelineLayout = 0L;
                pipeline = 0L;
                sbtBuffer = null;
                return result;
            } finally {
                if (sbtBuffer != null) {
                    sbtBuffer.close();
                }
                if (pipeline != 0L) {
                    VK10.vkDestroyPipeline(device, pipeline, null);
                }
                if (pipelineLayout != 0L) {
                    VK10.vkDestroyPipelineLayout(device, pipelineLayout, null);
                }
                destroyShaderModule(device, closestHitModule);
                destroyShaderModule(device, missModule);
                destroyShaderModule(device, raygenModule);
            }
        }
    }

    String summary(String name) {
        return name
                + "{pipeline=0x" + Long.toHexString(pipeline)
                + ", layout=0x" + Long.toHexString(pipelineLayout)
                + ", recursionDepth=" + recursionDepth
                + ", groups=" + GROUP_COUNT
                + ", sbtStride=" + shaderBindingTableLayout.strideBytes()
                + ", sbtBytes=" + shaderBindingTableLayout.totalBytes()
                + ", raygenOffset=" + shaderBindingTableLayout.raygen().offsetBytes()
                + ", missOffset=" + shaderBindingTableLayout.miss().offsetBytes()
                + ", hitOffset=" + shaderBindingTableLayout.hit().offsetBytes()
                + ", " + shaderBindingTableBuffer.summary("sbtBuffer")
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        shaderBindingTableBuffer.close();
        VK10.vkDestroyPipeline(device, pipeline, null);
        VK10.vkDestroyPipelineLayout(device, pipelineLayout, null);
    }

    private static long createEmptyPipelineLayout(MemoryStack stack, VkDevice device) {
        VkPipelineLayoutCreateInfo createInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                .sType$Default();
        LongBuffer handle = stack.longs(0L);
        checkVk(VK10.vkCreatePipelineLayout(device, createInfo, null, handle), "vkCreatePipelineLayout");
        return handle.get(0);
    }

    private static long createPipeline(
            MemoryStack stack,
            VkDevice device,
            long pipelineLayout,
            long raygenModule,
            long missModule,
            long closestHitModule
    ) {
        ByteBuffer mainEntryPoint = stack.UTF8("main");
        VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(3, stack);
        shaderStage(stages.get(RAYGEN_STAGE), KHRRayTracingPipeline.VK_SHADER_STAGE_RAYGEN_BIT_KHR, raygenModule, mainEntryPoint);
        shaderStage(stages.get(MISS_STAGE), KHRRayTracingPipeline.VK_SHADER_STAGE_MISS_BIT_KHR, missModule, mainEntryPoint);
        shaderStage(
                stages.get(CLOSEST_HIT_STAGE),
                KHRRayTracingPipeline.VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR,
                closestHitModule,
                mainEntryPoint
        );

        VkRayTracingShaderGroupCreateInfoKHR.Buffer groups = VkRayTracingShaderGroupCreateInfoKHR.calloc(GROUP_COUNT, stack);
        generalShaderGroup(groups.get(0), RAYGEN_STAGE);
        generalShaderGroup(groups.get(1), MISS_STAGE);
        trianglesHitGroup(groups.get(2), CLOSEST_HIT_STAGE);

        VkRayTracingPipelineCreateInfoKHR.Buffer createInfo = VkRayTracingPipelineCreateInfoKHR.calloc(1, stack);
        createInfo.get(0)
                .sType$Default()
                .pStages(stages)
                .pGroups(groups)
                .maxPipelineRayRecursionDepth(1)
                .layout(pipelineLayout)
                .basePipelineHandle(VK10.VK_NULL_HANDLE)
                .basePipelineIndex(-1);

        LongBuffer pipelineHandle = stack.longs(0L);
        checkVk(
                KHRRayTracingPipeline.vkCreateRayTracingPipelinesKHR(
                        device,
                        VK10.VK_NULL_HANDLE,
                        VK10.VK_NULL_HANDLE,
                        createInfo,
                        null,
                        pipelineHandle
                ),
                "vkCreateRayTracingPipelinesKHR"
        );
        return pipelineHandle.get(0);
    }

    private static void shaderStage(
            VkPipelineShaderStageCreateInfo stage,
            int stageFlag,
            long shaderModule,
            ByteBuffer entryPoint
    ) {
        stage.sType$Default()
                .stage(stageFlag)
                .module(shaderModule)
                .pName(entryPoint);
    }

    private static void generalShaderGroup(VkRayTracingShaderGroupCreateInfoKHR group, int generalStageIndex) {
        group.sType$Default()
                .type(KHRRayTracingPipeline.VK_RAY_TRACING_SHADER_GROUP_TYPE_GENERAL_KHR)
                .generalShader(generalStageIndex)
                .closestHitShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR)
                .anyHitShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR)
                .intersectionShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR);
    }

    private static void trianglesHitGroup(VkRayTracingShaderGroupCreateInfoKHR group, int closestHitStageIndex) {
        group.sType$Default()
                .type(KHRRayTracingPipeline.VK_RAY_TRACING_SHADER_GROUP_TYPE_TRIANGLES_HIT_GROUP_KHR)
                .generalShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR)
                .closestHitShader(closestHitStageIndex)
                .anyHitShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR)
                .intersectionShader(KHRRayTracingPipeline.VK_SHADER_UNUSED_KHR);
    }

    private static byte[] queryShaderGroupHandles(
            RtRayTracingPipelineProperties properties,
            VkDevice device,
            long pipeline
    ) {
        int handleBytes = properties.shaderGroupHandleSize() * GROUP_COUNT;
        ByteBuffer handles = MemoryUtil.memAlloc(handleBytes);
        try {
            checkVk(
                    KHRRayTracingPipeline.vkGetRayTracingShaderGroupHandlesKHR(
                            device,
                            pipeline,
                            0,
                            GROUP_COUNT,
                            handles
                    ),
                    "vkGetRayTracingShaderGroupHandlesKHR"
            );
            byte[] copy = new byte[handleBytes];
            handles.get(0, copy);
            return copy;
        } finally {
            MemoryUtil.memFree(handles);
        }
    }

    private static RtGpuBuffer createShaderBindingTableBuffer(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            byte[] shaderBindingTable
    ) {
        RtGpuBuffer buffer = RtGpuBuffer.createDeviceAddressBuffer(
                device,
                allocator,
                shaderBindingTable.length,
                VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT
                        | KHRRayTracingPipeline.VK_BUFFER_USAGE_SHADER_BINDING_TABLE_BIT_KHR
        );
        boolean uploaded = false;
        try {
            commandContext.submitOneTime((commandBuffer, commandStack) ->
                    recordByteArrayUpload(commandBuffer, buffer.buffer(), shaderBindingTable)
            );
            uploaded = true;
            return buffer;
        } finally {
            if (!uploaded) {
                buffer.close();
            }
        }
    }

    private static void recordByteArrayUpload(VkCommandBuffer commandBuffer, long buffer, byte[] values) {
        ByteBuffer upload = MemoryUtil.memAlloc(values.length);
        try {
            upload.put(values).flip();
            for (int offset = 0; offset < values.length; offset += MAX_UPDATE_BUFFER_BYTES) {
                int count = Math.min(MAX_UPDATE_BUFFER_BYTES, values.length - offset);
                ByteBuffer chunk = upload.duplicate();
                chunk.position(offset);
                chunk.limit(offset + count);
                VK10.vkCmdUpdateBuffer(commandBuffer, buffer, offset, chunk.slice());
            }
        } finally {
            MemoryUtil.memFree(upload);
        }
    }

    private static long createShaderModule(MemoryStack stack, VkDevice device, byte[] spirv) {
        if (spirv.length == 0 || spirv.length % Integer.BYTES != 0) {
            throw new IllegalArgumentException("SPIR-V bytecode size must be positive and 4-byte aligned");
        }
        ByteBuffer code = MemoryUtil.memAlloc(spirv.length);
        try {
            code.put(spirv).flip();
            VkShaderModuleCreateInfo createInfo = VkShaderModuleCreateInfo.calloc(stack)
                    .sType$Default()
                    .pCode(code);
            LongBuffer handle = stack.longs(0L);
            checkVk(VK10.vkCreateShaderModule(device, createInfo, null, handle), "vkCreateShaderModule");
            return handle.get(0);
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    private static byte[] compileShader(String resourcePath, int shaderKind) {
        String source = readUtf8Resource(resourcePath);
        long compiler = Shaderc.shaderc_compiler_initialize();
        if (compiler == 0L) {
            throw new IllegalStateException("shaderc_compiler_initialize returned null");
        }
        long options = Shaderc.shaderc_compile_options_initialize();
        if (options == 0L) {
            Shaderc.shaderc_compiler_release(compiler);
            throw new IllegalStateException("shaderc_compile_options_initialize returned null");
        }
        long result = 0L;
        try {
            Shaderc.shaderc_compile_options_set_source_language(options, Shaderc.shaderc_source_language_glsl);
            Shaderc.shaderc_compile_options_set_target_env(
                    options,
                    Shaderc.shaderc_target_env_vulkan,
                    Shaderc.shaderc_env_version_vulkan_1_2
            );
            Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_performance);
            result = Shaderc.shaderc_compile_into_spv(compiler, source, shaderKind, resourcePath, "main", options);
            if (result == 0L) {
                throw new IllegalStateException("shaderc_compile_into_spv returned null for " + resourcePath);
            }
            int status = Shaderc.shaderc_result_get_compilation_status(result);
            if (status != Shaderc.shaderc_compilation_status_success) {
                throw new IllegalStateException(
                        "shaderc failed for " + resourcePath + ": " + Shaderc.shaderc_result_get_error_message(result)
                );
            }

            long length = Shaderc.shaderc_result_get_length(result);
            if (length <= 0L || length > Integer.MAX_VALUE) {
                throw new IllegalStateException("shaderc returned invalid SPIR-V length for " + resourcePath + ": " + length);
            }
            ByteBuffer bytes = Shaderc.shaderc_result_get_bytes(result, length);
            byte[] copy = new byte[(int) length];
            bytes.get(0, copy);
            return copy;
        } finally {
            if (result != 0L) {
                Shaderc.shaderc_result_release(result);
            }
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static String readUtf8Resource(String resourcePath) {
        ClassLoader loader = RtRayTracingPipeline.class.getClassLoader();
        try (InputStream stream = loader.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IllegalStateException("shader resource not found: " + resourcePath);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("failed to read shader resource: " + resourcePath, ex);
        }
    }

    private static void destroyShaderModule(VkDevice device, long shaderModule) {
        if (shaderModule != 0L) {
            VK10.vkDestroyShaderModule(device, shaderModule, null);
        }
    }

    private static void checkVk(int result, String stage) {
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException(stage + " failed: " + vkResultName(result));
        }
    }

    private static String vkResultName(int result) {
        return switch (result) {
            case VK10.VK_SUCCESS -> "VK_SUCCESS";
            case VK10.VK_ERROR_OUT_OF_HOST_MEMORY -> "VK_ERROR_OUT_OF_HOST_MEMORY";
            case VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY -> "VK_ERROR_OUT_OF_DEVICE_MEMORY";
            case VK10.VK_ERROR_INITIALIZATION_FAILED -> "VK_ERROR_INITIALIZATION_FAILED";
            case VK10.VK_ERROR_DEVICE_LOST -> "VK_ERROR_DEVICE_LOST";
            default -> Integer.toString(result);
        };
    }
}
