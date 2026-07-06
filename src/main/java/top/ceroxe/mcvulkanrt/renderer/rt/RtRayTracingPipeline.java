package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkRayTracingPipelineCreateInfoKHR;
import org.lwjgl.vulkan.VkRayTracingShaderGroupCreateInfoKHR;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkStridedDeviceAddressRegionKHR;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSetAccelerationStructureKHR;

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
 * <p>The bootstrap owns a tiny descriptor set and storage image on purpose: a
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
    private static final int BOOTSTRAP_OUTPUT_FORMAT = VK10.VK_FORMAT_R8G8B8A8_UNORM;
    private static final int TLAS_BINDING = 0;
    private static final int OUTPUT_BINDING = 1;

    private final VkDevice device;
    private final long descriptorSetLayout;
    private final long descriptorPool;
    private final long descriptorSet;
    private final long pipelineLayout;
    private final long pipeline;
    private long boundTopLevelAccelerationStructure;
    private final RtGpuBuffer shaderBindingTableBuffer;
    private final int shaderBindingTableBaseOffsetBytes;
    private final RtGpuImage outputImage;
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
            long boundTopLevelAccelerationStructure,
            RtGpuBuffer shaderBindingTableBuffer,
            int shaderBindingTableBaseOffsetBytes,
            RtGpuImage outputImage,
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
        this.boundTopLevelAccelerationStructure = boundTopLevelAccelerationStructure;
        this.shaderBindingTableBuffer = Objects.requireNonNull(shaderBindingTableBuffer, "shaderBindingTableBuffer");
        if (shaderBindingTableBaseOffsetBytes < 0) {
            throw new IllegalArgumentException("shaderBindingTableBaseOffsetBytes must not be negative");
        }
        this.shaderBindingTableBaseOffsetBytes = shaderBindingTableBaseOffsetBytes;
        this.outputImage = Objects.requireNonNull(outputImage, "outputImage");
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
            RtAccelerationStructure topLevelAccelerationStructure,
            RtRayTracingPipelineProperties properties
    ) {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(commandContext, "commandContext");
        Objects.requireNonNull(topLevelAccelerationStructure, "topLevelAccelerationStructure");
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
            int sbtBaseOffsetBytes = 0;
            RtGpuImage outputImage = null;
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
                outputImage = createOutputImage(device, allocator);
                readbackBuffer = createReadbackBuffer(device, allocator);
                descriptorPool = createDescriptorPool(stack, device);
                descriptorSet = allocateDescriptorSet(stack, device, descriptorPool, descriptorSetLayout);
                updateDescriptors(stack, device, descriptorSet, topLevelAccelerationStructure, outputImage);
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
                        shaderBindingTable.bytes(),
                        shaderBindingTable.layout()
                );
                sbtBaseOffsetBytes = shaderBindingTableBaseOffsetBytes(
                        sbtBuffer.deviceAddress(),
                        shaderBindingTable.layout().baseAlignmentBytes()
                );
                BootstrapReadback bootstrapReadback = dispatchBootstrapAndReadback(
                        commandContext,
                        pipelineLayout,
                        pipeline,
                        descriptorSet,
                        sbtBuffer,
                        sbtBaseOffsetBytes,
                        outputImage,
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
                        topLevelAccelerationStructure.handle(),
                        sbtBuffer,
                        sbtBaseOffsetBytes,
                        outputImage,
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
                outputImage = null;
                return result;
            } finally {
                if (readbackBuffer != null) {
                    readbackBuffer.close();
                }
                if (outputImage != null) {
                    outputImage.close();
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

    static int bootstrapOutputFormat() {
        return BOOTSTRAP_OUTPUT_FORMAT;
    }

    synchronized void bindTopLevelAccelerationStructure(RtAccelerationStructure topLevelAccelerationStructure) {
        Objects.requireNonNull(topLevelAccelerationStructure, "topLevelAccelerationStructure");
        if (closed) {
            throw new IllegalStateException("ray tracing pipeline is already closed");
        }
        if (boundTopLevelAccelerationStructure == topLevelAccelerationStructure.handle()) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            updateTopLevelAccelerationStructureDescriptor(stack, device, descriptorSet, topLevelAccelerationStructure);
        }
        boundTopLevelAccelerationStructure = topLevelAccelerationStructure.handle();
    }

    String summary(String name) {
        return name
                + "{pipeline=0x" + Long.toHexString(pipeline)
                + ", layout=0x" + Long.toHexString(pipelineLayout)
                + ", recursionDepth=" + recursionDepth
                + ", groups=" + GROUP_COUNT
                + ", sbtStride=" + shaderBindingTableLayout.strideBytes()
                + ", sbtBytes=" + shaderBindingTableLayout.totalBytes()
                + ", sbtBaseOffset=" + shaderBindingTableBaseOffsetBytes
                + ", raygenOffset=" + shaderBindingTableLayout.raygen().offsetBytes()
                + ", missOffset=" + shaderBindingTableLayout.miss().offsetBytes()
                + ", hitOffset=" + shaderBindingTableLayout.hit().offsetBytes()
                + ", descriptorSet=0x" + Long.toHexString(descriptorSet)
                + ", tlasDescriptor=0x" + Long.toHexString(boundTopLevelAccelerationStructure)
                + ", bootstrapDispatches=" + bootstrapDispatches
                + ", bootstrapDispatch=" + bootstrapDispatchWidth + "x" + bootstrapDispatchHeight
                + ", " + bootstrapReadback.summary("bootstrapReadback")
                + ", " + outputImage.summary("bootstrapOutputImage")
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
        outputImage.close();
    }

    private static long createDescriptorSetLayout(MemoryStack stack, VkDevice device) {
        VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(2, stack);
        bindings.get(0)
                .binding(TLAS_BINDING)
                .descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                .descriptorCount(1)
                .stageFlags(KHRRayTracingPipeline.VK_SHADER_STAGE_RAYGEN_BIT_KHR);
        bindings.get(1)
                .binding(OUTPUT_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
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
        VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(2, stack);
        poolSizes.get(0)
                .type(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                .descriptorCount(1);
        poolSizes.get(1)
                .type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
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

    private static void updateDescriptors(
            MemoryStack stack,
            VkDevice device,
            long descriptorSet,
            RtAccelerationStructure topLevelAccelerationStructure,
            RtGpuImage outputImage
    ) {
        VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureInfo =
                accelerationStructureDescriptorInfo(stack, topLevelAccelerationStructure);

        VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
        imageInfo.get(0)
                .sampler(VK10.VK_NULL_HANDLE)
                .imageView(outputImage.imageView())
                .imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);

        VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
        writeTopLevelAccelerationStructureDescriptor(writes.get(0), descriptorSet, accelerationStructureInfo);
        writes.get(1)
                .sType$Default()
                .dstSet(descriptorSet)
                .dstBinding(OUTPUT_BINDING)
                .dstArrayElement(0)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                .descriptorCount(1)
                .pImageInfo(imageInfo);
        VK10.vkUpdateDescriptorSets(device, writes, null);
    }

    private static void updateTopLevelAccelerationStructureDescriptor(
            MemoryStack stack,
            VkDevice device,
            long descriptorSet,
            RtAccelerationStructure topLevelAccelerationStructure
    ) {
        VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureInfo =
                accelerationStructureDescriptorInfo(stack, topLevelAccelerationStructure);

        VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
        writeTopLevelAccelerationStructureDescriptor(write.get(0), descriptorSet, accelerationStructureInfo);
        VK10.vkUpdateDescriptorSets(device, write, null);
    }

    private static VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureDescriptorInfo(
            MemoryStack stack,
            RtAccelerationStructure topLevelAccelerationStructure
    ) {
        return VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack)
                .sType$Default()
                .accelerationStructureCount(1)
                .pAccelerationStructures(stack.longs(topLevelAccelerationStructure.handle()));
    }

    private static void writeTopLevelAccelerationStructureDescriptor(
            VkWriteDescriptorSet write,
            long descriptorSet,
            VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureInfo
    ) {
        write
                .sType$Default()
                .pNext(accelerationStructureInfo.address())
                .dstSet(descriptorSet)
                .dstBinding(TLAS_BINDING)
                .dstArrayElement(0)
                .descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                .descriptorCount(1);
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
            byte[] shaderBindingTable,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout layout
    ) {
        Objects.requireNonNull(shaderBindingTable, "shaderBindingTable");
        Objects.requireNonNull(layout, "layout");
        if (shaderBindingTable.length != layout.totalBytes()) {
            throw new IllegalArgumentException("shaderBindingTable length must match SBT layout totalBytes");
        }
        long bufferBytes = checkedAdd(shaderBindingTable.length, layout.baseAlignmentBytes());
        RtGpuBuffer buffer = RtGpuBuffer.createDeviceAddressBuffer(
                device,
                allocator,
                bufferBytes,
                VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT
                        | KHRRayTracingPipeline.VK_BUFFER_USAGE_SHADER_BINDING_TABLE_BIT_KHR
        );
        boolean uploaded = false;
        try {
            int baseOffsetBytes = shaderBindingTableBaseOffsetBytes(buffer.deviceAddress(), layout.baseAlignmentBytes());
            validateBufferRange(baseOffsetBytes, shaderBindingTable.length, buffer.sizeBytes(), "SBT upload");
            commandContext.submitOneTime((commandBuffer, commandStack) -> {
                recordByteArrayUpload(commandBuffer, buffer.buffer(), baseOffsetBytes, shaderBindingTable);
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

    private static RtGpuImage createOutputImage(VkDevice device, long allocator) {
        return RtGpuImage.createStorageImage(
                device,
                allocator,
                BOOTSTRAP_OUTPUT_WIDTH,
                BOOTSTRAP_OUTPUT_HEIGHT,
                BOOTSTRAP_OUTPUT_FORMAT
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
            int shaderBindingTableBaseOffsetBytes,
            RtGpuImage outputImage,
            RtGpuBuffer readbackBuffer,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout layout
    ) {
        commandContext.submitOneTime((commandBuffer, commandStack) -> {
            recordImageLayoutTransition(
                    commandBuffer,
                    commandStack,
                    outputImage.image(),
                    VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    0,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
            );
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
                    shaderBindingTableBaseOffsetBytes,
                    layout,
                    layout.raygen()
            );
            VkStridedDeviceAddressRegionKHR missRegion = sbtRegion(
                    commandStack,
                    shaderBindingTableBuffer,
                    shaderBindingTableBaseOffsetBytes,
                    layout,
                    layout.miss()
            );
            VkStridedDeviceAddressRegionKHR hitRegion = sbtRegion(
                    commandStack,
                    shaderBindingTableBuffer,
                    shaderBindingTableBaseOffsetBytes,
                    layout,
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
            recordImageLayoutTransition(
                    commandBuffer,
                    commandStack,
                    outputImage.image(),
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
            );
            recordImageToBufferCopy(commandBuffer, commandStack, outputImage, readbackBuffer.buffer());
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
            int shaderBindingTableBaseOffsetBytes,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout layout,
            RtRayTracingPipelineProperties.Region region
    ) {
        long deviceAddress = addDeviceAddressOffset(
                addDeviceAddressOffset(shaderBindingTableBuffer.deviceAddress(), shaderBindingTableBaseOffsetBytes),
                region.offsetBytes()
        );
        requireAligned(deviceAddress, layout.baseAlignmentBytes(), "SBT region deviceAddress");
        return VkStridedDeviceAddressRegionKHR.calloc(stack)
                .deviceAddress(deviceAddress)
                .stride(region.strideBytes())
                .size(region.sizeBytes());
    }

    private static void recordImageToBufferCopy(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtGpuImage sourceImage,
            long destinationBuffer
    ) {
        VkBufferImageCopy.Buffer copyRegion = VkBufferImageCopy.calloc(1, stack);
        copyRegion.get(0)
                .bufferOffset(0L)
                .bufferRowLength(0)
                .bufferImageHeight(0);
        copyRegion.get(0).imageSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        copyRegion.get(0).imageOffset()
                .x(0)
                .y(0)
                .z(0);
        copyRegion.get(0).imageExtent()
                .width(sourceImage.width())
                .height(sourceImage.height())
                .depth(1);
        VK10.vkCmdCopyImageToBuffer(
                commandBuffer,
                sourceImage.image(),
                VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                destinationBuffer,
                copyRegion
        );
    }

    private static void recordImageLayoutTransition(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            long image,
            int oldLayout,
            int newLayout,
            int sourceAccessMask,
            int destinationAccessMask,
            int sourceStageMask,
            int destinationStageMask
    ) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0)
                .sType$Default()
                .srcAccessMask(sourceAccessMask)
                .dstAccessMask(destinationAccessMask)
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0)
                .levelCount(1)
                .baseArrayLayer(0)
                .layerCount(1);
        VK10.vkCmdPipelineBarrier(
                commandBuffer,
                sourceStageMask,
                destinationStageMask,
                0,
                null,
                null,
                barrier
        );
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

    private static int shaderBindingTableBaseOffsetBytes(long bufferDeviceAddress, int baseAlignmentBytes) {
        if (baseAlignmentBytes <= 0) {
            throw new IllegalArgumentException("SBT base alignment must be positive");
        }
        long remainder = Long.remainderUnsigned(bufferDeviceAddress, baseAlignmentBytes);
        long padding = remainder == 0L ? 0L : baseAlignmentBytes - remainder;
        return checkedToInt(padding, "SBT base offset");
    }

    private static void validateBufferRange(long offsetBytes, long sizeBytes, long bufferBytes, String label) {
        if (offsetBytes < 0L || sizeBytes < 0L || bufferBytes < 0L) {
            throw new IllegalArgumentException(label + " range values must not be negative");
        }
        if (checkedAdd(offsetBytes, sizeBytes) > bufferBytes) {
            throw new IllegalStateException(
                    label
                            + " range exceeds buffer: offset="
                            + offsetBytes
                            + ", size="
                            + sizeBytes
                            + ", buffer="
                            + bufferBytes
            );
        }
    }

    private static void requireAligned(long value, int alignmentBytes, String label) {
        if (alignmentBytes <= 0) {
            throw new IllegalArgumentException(label + " alignment must be positive");
        }
        if (Long.remainderUnsigned(value, alignmentBytes) != 0L) {
            throw new IllegalStateException(label + " must be aligned to " + alignmentBytes + " bytes");
        }
    }

    private static long addDeviceAddressOffset(long deviceAddress, long offsetBytes) {
        if (offsetBytes < 0L) {
            throw new IllegalArgumentException("device address offset must not be negative");
        }
        long result = deviceAddress + offsetBytes;
        if (Long.compareUnsigned(result, deviceAddress) < 0) {
            throw new IllegalArgumentException("device address overflow");
        }
        return result;
    }

    private static long checkedAdd(long left, long right) {
        long result = left + right;
        if (((left ^ result) & (right ^ result)) < 0L) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    private static int checkedToInt(long value, String label) {
        if (value < 0L || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(label + " outside int range: " + value);
        }
        return (int) value;
    }

    private static void recordByteArrayUpload(
            VkCommandBuffer commandBuffer,
            long buffer,
            long targetOffsetBytes,
            byte[] values
    ) {
        if ((targetOffsetBytes & 3L) != 0L || (values.length & 3) != 0) {
            throw new IllegalArgumentException("vkCmdUpdateBuffer requires 4-byte aligned offset and byte count");
        }
        ByteBuffer upload = MemoryUtil.memAlloc(values.length);
        try {
            upload.put(values).flip();
            for (int offset = 0; offset < values.length; offset += MAX_UPDATE_BUFFER_BYTES) {
                int count = Math.min(MAX_UPDATE_BUFFER_BYTES, values.length - offset);
                ByteBuffer chunk = upload.duplicate();
                chunk.position(offset);
                chunk.limit(offset + count);
                VK10.vkCmdUpdateBuffer(commandBuffer, buffer, checkedAdd(targetOffsetBytes, offset), chunk.slice());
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
            BootstrapReadback readback = new BootstrapReadback(origin, center, last, checksum(bytes));
            assertPixel(origin, expectedPixel(0, 0, width, height), 0, 0, readback);
            assertPixel(center, expectedPixel(centerX, centerY, width, height), centerX, centerY, readback);
            assertPixel(last, expectedPixel(width - 1, height - 1, width, height), width - 1, height - 1, readback);
            return readback;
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
            boolean bootstrapTriangleHit = x < width / 2;
            return bootstrapTriangleHit ? rgba8(255, 0, 0, 255) : rgba8(0, 255, 0, 255);
        }

        private static int rgba8(int red, int green, int blue, int alpha) {
            return red | (green << 8) | (blue << 16) | (alpha << 24);
        }

        private static void assertPixel(int actual, int expected, int x, int y, BootstrapReadback readback) {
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
                                + ", "
                                + readback.summary("readback")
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
