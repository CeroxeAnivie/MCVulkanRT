package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkRayTracingPipelineCreateInfoKHR;
import org.lwjgl.vulkan.VkRayTracingShaderGroupCreateInfoKHR;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkStridedDeviceAddressRegionKHR;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;

/**
 * Minimal ray tracing pipeline bootstrap.
 *
 * <p>The bootstrap owns a tiny descriptor set and storage buffer on purpose: a
 * pipeline that only gets created can still hide broken SBT regions, descriptor
 * layout drift, or shader write hazards. This path submits one real
 * {@code vkCmdTraceRaysKHR}, copies the shader output back through a staging
 * buffer, and validates deterministic pixels before the backend advertises RT
 * pipeline readiness.</p>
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
    private static final int BOOTSTRAP_OUTPUT_WIDTH = 64;
    private static final int BOOTSTRAP_OUTPUT_HEIGHT = 64;
    private static final int OUTPUT_BINDING = 0;

    private final VkDevice device;
    private final long descriptorSetLayout;
    private final long descriptorPool;
    private final long descriptorSet;
    private final long pipelineLayout;
    private final long pipeline;
    private final RtGpuBuffer shaderBindingTableBuffer;
    private final RtGpuBuffer outputBuffer;
    private final RtRayTracingPipelineProperties.ShaderBindingTableLayout shaderBindingTableLayout;
    private final BootstrapReadback bootstrapReadback;
    private final int recursionDepth;
    private final int bootstrapDispatchWidth;
    private final int bootstrapDispatchHeight;
    private final int bootstrapDispatches;
    private boolean closed;

    private RtRayTracingPipeline(
            VkDevice device,
            long descriptorSetLayout,
            long descriptorPool,
            long descriptorSet,
            long pipelineLayout,
            long pipeline,
            RtGpuBuffer shaderBindingTableBuffer,
            RtGpuBuffer outputBuffer,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout shaderBindingTableLayout,
            BootstrapReadback bootstrapReadback,
            int recursionDepth,
            int bootstrapDispatchWidth,
            int bootstrapDispatchHeight,
            int bootstrapDispatches
    ) {
        this.device = Objects.requireNonNull(device, "device");
        this.descriptorSetLayout = descriptorSetLayout;
        this.descriptorPool = descriptorPool;
        this.descriptorSet = descriptorSet;
        this.pipelineLayout = pipelineLayout;
        this.pipeline = pipeline;
        this.shaderBindingTableBuffer = Objects.requireNonNull(shaderBindingTableBuffer, "shaderBindingTableBuffer");
        this.outputBuffer = Objects.requireNonNull(outputBuffer, "outputBuffer");
        this.shaderBindingTableLayout = Objects.requireNonNull(shaderBindingTableLayout, "shaderBindingTableLayout");
        this.bootstrapReadback = Objects.requireNonNull(bootstrapReadback, "bootstrapReadback");
        this.recursionDepth = recursionDepth;
        this.bootstrapDispatchWidth = bootstrapDispatchWidth;
        this.bootstrapDispatchHeight = bootstrapDispatchHeight;
        this.bootstrapDispatches = bootstrapDispatches;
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
            long descriptorSetLayout = 0L;
            long descriptorPool = 0L;
            long descriptorSet = 0L;
            long pipelineLayout = 0L;
            long pipeline = 0L;
            RtGpuBuffer sbtBuffer = null;
            RtGpuBuffer outputBuffer = null;
            RtGpuBuffer readbackBuffer = null;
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
                descriptorSetLayout = createDescriptorSetLayout(stack, device);
                outputBuffer = createOutputBuffer(device, allocator);
                readbackBuffer = createReadbackBuffer(device, allocator);
                descriptorPool = createDescriptorPool(stack, device);
                descriptorSet = allocateDescriptorSet(stack, device, descriptorPool, descriptorSetLayout);
                updateOutputDescriptor(stack, device, descriptorSet, outputBuffer);
                pipelineLayout = createPipelineLayout(stack, device, descriptorSetLayout);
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
                BootstrapReadback bootstrapReadback = dispatchBootstrapAndReadback(
                        commandContext,
                        pipelineLayout,
                        pipeline,
                        descriptorSet,
                        sbtBuffer,
                        outputBuffer,
                        readbackBuffer,
                        shaderBindingTable.layout()
                );

                RtRayTracingPipeline result = new RtRayTracingPipeline(
                        device,
                        descriptorSetLayout,
                        descriptorPool,
                        descriptorSet,
                        pipelineLayout,
                        pipeline,
                        sbtBuffer,
                        outputBuffer,
                        shaderBindingTable.layout(),
                        bootstrapReadback,
                        1,
                        BOOTSTRAP_OUTPUT_WIDTH,
                        BOOTSTRAP_OUTPUT_HEIGHT,
                        1
                );
                descriptorSetLayout = 0L;
                descriptorPool = 0L;
                descriptorSet = 0L;
                pipelineLayout = 0L;
                pipeline = 0L;
                sbtBuffer = null;
                outputBuffer = null;
                return result;
            } finally {
                if (readbackBuffer != null) {
                    readbackBuffer.close();
                }
                if (outputBuffer != null) {
                    outputBuffer.close();
                }
                if (sbtBuffer != null) {
                    sbtBuffer.close();
                }
                if (pipeline != 0L) {
                    VK10.vkDestroyPipeline(device, pipeline, null);
                }
                if (pipelineLayout != 0L) {
                    VK10.vkDestroyPipelineLayout(device, pipelineLayout, null);
                }
                if (descriptorPool != 0L) {
                    VK10.vkDestroyDescriptorPool(device, descriptorPool, null);
                }
                if (descriptorSetLayout != 0L) {
                    VK10.vkDestroyDescriptorSetLayout(device, descriptorSetLayout, null);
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
                + ", descriptorSet=0x" + Long.toHexString(descriptorSet)
                + ", bootstrapDispatches=" + bootstrapDispatches
                + ", bootstrapDispatch=" + bootstrapDispatchWidth + "x" + bootstrapDispatchHeight
                + ", " + bootstrapReadback.summary("bootstrapReadback")
                + ", " + outputBuffer.summary("bootstrapOutput")
                + ", " + shaderBindingTableBuffer.summary("sbtBuffer")
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        VK10.vkDestroyPipeline(device, pipeline, null);
        VK10.vkDestroyPipelineLayout(device, pipelineLayout, null);
        VK10.vkDestroyDescriptorPool(device, descriptorPool, null);
        VK10.vkDestroyDescriptorSetLayout(device, descriptorSetLayout, null);
        shaderBindingTableBuffer.close();
        outputBuffer.close();
    }

    private static long createDescriptorSetLayout(MemoryStack stack, VkDevice device) {
        VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(1, stack);
        bindings.get(0)
                .binding(OUTPUT_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .stageFlags(KHRRayTracingPipeline.VK_SHADER_STAGE_RAYGEN_BIT_KHR);

        VkDescriptorSetLayoutCreateInfo createInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                .sType$Default()
                .pBindings(bindings);
        LongBuffer handle = stack.longs(0L);
        checkVk(VK10.vkCreateDescriptorSetLayout(device, createInfo, null, handle), "vkCreateDescriptorSetLayout");
        return handle.get(0);
    }

    private static long createDescriptorPool(MemoryStack stack, VkDevice device) {
        VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(1, stack);
        poolSizes.get(0)
                .type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1);
        VkDescriptorPoolCreateInfo createInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                .sType$Default()
                .maxSets(1)
                .pPoolSizes(poolSizes);
        LongBuffer handle = stack.longs(0L);
        checkVk(VK10.vkCreateDescriptorPool(device, createInfo, null, handle), "vkCreateDescriptorPool");
        return handle.get(0);
    }

    private static long allocateDescriptorSet(
            MemoryStack stack,
            VkDevice device,
            long descriptorPool,
            long descriptorSetLayout
    ) {
        VkDescriptorSetAllocateInfo allocateInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                .sType$Default()
                .descriptorPool(descriptorPool)
                .pSetLayouts(stack.longs(descriptorSetLayout));
        LongBuffer handle = stack.longs(0L);
        checkVk(VK10.vkAllocateDescriptorSets(device, allocateInfo, handle), "vkAllocateDescriptorSets");
        return handle.get(0);
    }

    private static void updateOutputDescriptor(
            MemoryStack stack,
            VkDevice device,
            long descriptorSet,
            RtGpuBuffer outputBuffer
    ) {
        VkDescriptorBufferInfo.Buffer bufferInfo = VkDescriptorBufferInfo.calloc(1, stack);
        bufferInfo.get(0)
                .buffer(outputBuffer.buffer())
                .offset(0L)
                .range(outputBuffer.sizeBytes());

        VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
        write.get(0)
                .sType$Default()
                .dstSet(descriptorSet)
                .dstBinding(OUTPUT_BINDING)
                .dstArrayElement(0)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .pBufferInfo(bufferInfo);
        VK10.vkUpdateDescriptorSets(device, write, null);
    }

    private static long createPipelineLayout(MemoryStack stack, VkDevice device, long descriptorSetLayout) {
        VkPipelineLayoutCreateInfo createInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                .sType$Default()
                .pSetLayouts(stack.longs(descriptorSetLayout));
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
            commandContext.submitOneTime((commandBuffer, commandStack) -> {
                recordByteArrayUpload(commandBuffer, buffer.buffer(), shaderBindingTable);
                recordMemoryBarrier(
                        commandBuffer,
                        commandStack,
                        VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK10.VK_ACCESS_SHADER_READ_BIT,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
                );
            });
            uploaded = true;
            return buffer;
        } finally {
            if (!uploaded) {
                buffer.close();
            }
        }
    }

    private static RtGpuBuffer createOutputBuffer(VkDevice device, long allocator) {
        return RtGpuBuffer.createDeviceAddressBuffer(
                device,
                allocator,
                (long) BOOTSTRAP_OUTPUT_WIDTH * BOOTSTRAP_OUTPUT_HEIGHT * Integer.BYTES,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT
        );
    }

    private static RtGpuBuffer createReadbackBuffer(VkDevice device, long allocator) {
        return RtGpuBuffer.createHostVisibleBuffer(
                device,
                allocator,
                (long) BOOTSTRAP_OUTPUT_WIDTH * BOOTSTRAP_OUTPUT_HEIGHT * Integer.BYTES,
                VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT
        );
    }

    private static BootstrapReadback dispatchBootstrapAndReadback(
            RtCommandContext commandContext,
            long pipelineLayout,
            long pipeline,
            long descriptorSet,
            RtGpuBuffer shaderBindingTableBuffer,
            RtGpuBuffer outputBuffer,
            RtGpuBuffer readbackBuffer,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout layout
    ) {
        commandContext.submitOneTime((commandBuffer, commandStack) -> {
            VK10.vkCmdBindPipeline(
                    commandBuffer,
                    KHRRayTracingPipeline.VK_PIPELINE_BIND_POINT_RAY_TRACING_KHR,
                    pipeline
            );
            VK10.vkCmdBindDescriptorSets(
                    commandBuffer,
                    KHRRayTracingPipeline.VK_PIPELINE_BIND_POINT_RAY_TRACING_KHR,
                    pipelineLayout,
                    0,
                    commandStack.longs(descriptorSet),
                    null
            );

            VkStridedDeviceAddressRegionKHR raygenRegion = sbtRegion(
                    commandStack,
                    shaderBindingTableBuffer,
                    layout.raygen()
            );
            VkStridedDeviceAddressRegionKHR missRegion = sbtRegion(
                    commandStack,
                    shaderBindingTableBuffer,
                    layout.miss()
            );
            VkStridedDeviceAddressRegionKHR hitRegion = sbtRegion(
                    commandStack,
                    shaderBindingTableBuffer,
                    layout.hit()
            );
            VkStridedDeviceAddressRegionKHR callableRegion = VkStridedDeviceAddressRegionKHR.calloc(commandStack);

            KHRRayTracingPipeline.vkCmdTraceRaysKHR(
                    commandBuffer,
                    raygenRegion,
                    missRegion,
                    hitRegion,
                    callableRegion,
                    BOOTSTRAP_OUTPUT_WIDTH,
                    BOOTSTRAP_OUTPUT_HEIGHT,
                    1
            );
            recordMemoryBarrier(
                    commandBuffer,
                    commandStack,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
            );
            recordBufferCopy(commandBuffer, commandStack, outputBuffer.buffer(), readbackBuffer.buffer(), outputBuffer.sizeBytes());
            recordMemoryBarrier(
                    commandBuffer,
                    commandStack,
                    VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK10.VK_ACCESS_HOST_READ_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_HOST_BIT
            );
        });
        return BootstrapReadback.verify(
                readbackBuffer.readBytes(),
                BOOTSTRAP_OUTPUT_WIDTH,
                BOOTSTRAP_OUTPUT_HEIGHT
        );
    }

    private static VkStridedDeviceAddressRegionKHR sbtRegion(
            MemoryStack stack,
            RtGpuBuffer shaderBindingTableBuffer,
            RtRayTracingPipelineProperties.Region region
    ) {
        return VkStridedDeviceAddressRegionKHR.calloc(stack)
                .deviceAddress(shaderBindingTableBuffer.deviceAddress() + region.offsetBytes())
                .stride(region.strideBytes())
                .size(region.sizeBytes());
    }

    private static void recordBufferCopy(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            long sourceBuffer,
            long destinationBuffer,
            long bytes
    ) {
        VkBufferCopy.Buffer copyRegion = VkBufferCopy.calloc(1, stack);
        copyRegion.get(0)
                .srcOffset(0L)
                .dstOffset(0L)
                .size(bytes);
        VK10.vkCmdCopyBuffer(commandBuffer, sourceBuffer, destinationBuffer, copyRegion);
    }

    private static void recordMemoryBarrier(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            int sourceAccessMask,
            int destinationAccessMask,
            int sourceStageMask,
            int destinationStageMask
    ) {
        VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
        barrier.get(0)
                .sType$Default()
                .srcAccessMask(sourceAccessMask)
                .dstAccessMask(destinationAccessMask);
        VK10.vkCmdPipelineBarrier(
                commandBuffer,
                sourceStageMask,
                destinationStageMask,
                0,
                barrier,
                null,
                null
        );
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

    private record BootstrapReadback(int origin, int center, int last, long checksum) {
        private static BootstrapReadback verify(byte[] bytes, int width, int height) {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("bootstrap readback dimensions must be positive");
            }
            long expectedBytes = (long) width * height * Integer.BYTES;
            if (expectedBytes > Integer.MAX_VALUE || bytes.length != (int) expectedBytes) {
                throw new IllegalStateException(
                        "bootstrap readback byte size mismatch: expected "
                                + expectedBytes
                                + ", actual "
                                + bytes.length
                );
            }

            int origin = pixel(bytes, width, 0, 0);
            int centerX = width / 2;
            int centerY = height / 2;
            int center = pixel(bytes, width, centerX, centerY);
            int last = pixel(bytes, width, width - 1, height - 1);
            assertPixel(origin, expectedPixel(0, 0, width, height), 0, 0);
            assertPixel(center, expectedPixel(centerX, centerY, width, height), centerX, centerY);
            assertPixel(last, expectedPixel(width - 1, height - 1, width, height), width - 1, height - 1);
            return new BootstrapReadback(origin, center, last, checksum(bytes));
        }

        private String summary(String name) {
            return name
                    + "{origin=" + hex(origin)
                    + ", center=" + hex(center)
                    + ", last=" + hex(last)
                    + ", checksum=" + hex(checksum)
                    + "}";
        }

        private static int pixel(byte[] bytes, int width, int x, int y) {
            int byteOffset = (y * width + x) * Integer.BYTES;
            return Byte.toUnsignedInt(bytes[byteOffset])
                    | (Byte.toUnsignedInt(bytes[byteOffset + 1]) << 8)
                    | (Byte.toUnsignedInt(bytes[byteOffset + 2]) << 16)
                    | (Byte.toUnsignedInt(bytes[byteOffset + 3]) << 24);
        }

        private static int expectedPixel(int x, int y, int width, int height) {
            int red = (x * 255) / Math.max(width - 1, 1);
            int green = (y * 255) / Math.max(height - 1, 1);
            return 0xff000000 | (red << 16) | (green << 8) | 0x40;
        }

        private static void assertPixel(int actual, int expected, int x, int y) {
            if (actual != expected) {
                throw new IllegalStateException(
                        "bootstrap ray tracing readback mismatch at ("
                                + x
                                + ","
                                + y
                                + "): expected "
                                + hex(expected)
                                + ", actual "
                                + hex(actual)
                );
            }
        }

        private static long checksum(byte[] bytes) {
            long result = 0xcbf29ce484222325L;
            for (byte value : bytes) {
                result ^= Byte.toUnsignedInt(value);
                result *= 0x100000001b3L;
            }
            return result;
        }

        private static String hex(int value) {
            return String.format(Locale.ROOT, "0x%08x", value);
        }

        private static String hex(long value) {
            return String.format(Locale.ROOT, "0x%016x", value);
        }
    }
}
