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
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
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
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import top.ceroxe.mcvulkanrt.renderer.RendererCore;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.RtPresentationBridge;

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
    private static final int DEFAULT_FRAME_OUTPUT_WIDTH = 320;
    private static final int DEFAULT_FRAME_OUTPUT_HEIGHT = 180;
    private static final int DEFAULT_FRAME_MAX_PIXELS = 1920 * 1080;
    private static final int DEFAULT_FRAME_DISPATCH_INTERVAL = 8;
    private static final int PRESENTATION_FRAME_DISPATCH_INTERVAL = 1;
    private static final int BOOTSTRAP_OUTPUT_FORMAT = VK10.VK_FORMAT_R8G8B8A8_UNORM;
    private static final String FRAME_OUTPUT_WIDTH_PROPERTY = "mcvulkanrt.rt.output.width";
    private static final String FRAME_OUTPUT_HEIGHT_PROPERTY = "mcvulkanrt.rt.output.height";
    private static final String FRAME_OUTPUT_MAX_PIXELS_PROPERTY = "mcvulkanrt.rt.output.maxPixels";
    private static final String FRAME_DISPATCH_INTERVAL_PROPERTY = "mcvulkanrt.rt.output.dispatchInterval";
    private static final String FRAME_READBACK_ENABLED_PROPERTY = "mcvulkanrt.rt.output.readback.enabled";
    private static final int FRAME_UNIFORM_BYTES = 96;
    private static final int WORLD_MODE = 0;
    private static final int BOOTSTRAP_MODE = 1;
    private static final int TLAS_BINDING = 0;
    private static final int OUTPUT_BINDING = 1;
    private static final int SECTION_RECORDS_BINDING = 2;
    private static final int FACE_RECORDS_BINDING = 3;
    private static final int FRAME_UNIFORMS_BINDING = 4;

    private final VkDevice device;
    private final long allocator;
    private final long descriptorSetLayout;
    private final long descriptorPool;
    private final long descriptorSet;
    private final long pipelineLayout;
    private final long pipeline;
    private long boundTopLevelAccelerationStructure;
    private final RtGpuBuffer shaderBindingTableBuffer;
    private final int shaderBindingTableBaseOffsetBytes;
    private RtGpuImage outputImage;
    private final RtGpuBuffer frameUniformBuffer;
    private RtGpuBuffer frameReadbackBuffer;
    private final RtRayTracingPipelineProperties.ShaderBindingTableLayout shaderBindingTableLayout;
    private final BootstrapReadback bootstrapReadback;
    private final FrameOutputConfig frameOutputConfig;
    private final int recursionDepth;
    private final int bootstrapDispatchWidth;
    private final int bootstrapDispatchHeight;
    private final int bootstrapDispatches;
    private final int frameDispatchInterval;
    private final boolean frameReadbackEnabled;
    private long observedFrameStates;
    private long skippedUnavailableFrameStates;
    private long skippedIntervalFrames;
    private long frameDispatches;
    private long outputResourceReallocations;
    private long lastFrameDispatchMillis;
    private long maxFrameDispatchMillis;
    private long totalFrameDispatchMillis;
    private RtFrameSnapshot lastFrameReadback;
    private int outputImageLayout;
    private boolean closed;

    private RtRayTracingPipeline(
            VkDevice device,
            long allocator,
            long descriptorSetLayout,
            long descriptorPool,
            long descriptorSet,
            long pipelineLayout,
            long pipeline,
            long boundTopLevelAccelerationStructure,
            RtGpuBuffer shaderBindingTableBuffer,
            int shaderBindingTableBaseOffsetBytes,
            RtGpuImage outputImage,
            RtGpuBuffer frameUniformBuffer,
            RtGpuBuffer frameReadbackBuffer,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout shaderBindingTableLayout,
            BootstrapReadback bootstrapReadback,
            FrameOutputConfig frameOutputConfig,
            int recursionDepth,
            int bootstrapDispatchWidth,
            int bootstrapDispatchHeight,
            int bootstrapDispatches,
            int frameDispatchInterval,
            boolean frameReadbackEnabled,
            int outputImageLayout
    ) {
        this.device = Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        this.allocator = allocator;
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
        this.frameUniformBuffer = Objects.requireNonNull(frameUniformBuffer, "frameUniformBuffer");
        this.frameReadbackBuffer = Objects.requireNonNull(frameReadbackBuffer, "frameReadbackBuffer");
        this.shaderBindingTableLayout = Objects.requireNonNull(shaderBindingTableLayout, "shaderBindingTableLayout");
        this.bootstrapReadback = Objects.requireNonNull(bootstrapReadback, "bootstrapReadback");
        this.frameOutputConfig = Objects.requireNonNull(frameOutputConfig, "frameOutputConfig");
        this.recursionDepth = recursionDepth;
        this.bootstrapDispatchWidth = bootstrapDispatchWidth;
        this.bootstrapDispatchHeight = bootstrapDispatchHeight;
        this.bootstrapDispatches = bootstrapDispatches;
        if (frameDispatchInterval <= 0) {
            throw new IllegalArgumentException("frameDispatchInterval must be positive");
        }
        this.frameDispatchInterval = frameDispatchInterval;
        this.frameReadbackEnabled = frameReadbackEnabled;
        this.outputImageLayout = outputImageLayout;
    }

    static RtRayTracingPipeline create(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            RtAccelerationStructure topLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            RtRayTracingPipelineProperties properties
    ) {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(commandContext, "commandContext");
        Objects.requireNonNull(topLevelAccelerationStructure, "topLevelAccelerationStructure");
        Objects.requireNonNull(sceneMaterialTable, "sceneMaterialTable");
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
            RtGpuBuffer frameUniformBuffer = null;
            RtGpuBuffer bootstrapReadbackBuffer = null;
            RtGpuBuffer frameReadbackBuffer = null;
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
                boolean frameReadbackEnabled = frameReadbackEnabledByProperties();
                FrameOutputConfig frameOutputConfig = frameOutputConfigByProperties(frameReadbackEnabled);
                FrameOutputExtent initialOutputExtent = frameOutputConfig.initialExtent();
                outputImage = createOutputImage(
                        device,
                        allocator,
                        initialOutputExtent.width(),
                        initialOutputExtent.height()
                );
                frameUniformBuffer = createFrameUniformBuffer(device, allocator);
                bootstrapReadbackBuffer = createReadbackBuffer(
                        device,
                        allocator,
                        BOOTSTRAP_OUTPUT_WIDTH,
                        BOOTSTRAP_OUTPUT_HEIGHT
                );
                frameReadbackBuffer = createReadbackBuffer(
                        device,
                        allocator,
                        initialOutputExtent.width(),
                        initialOutputExtent.height()
                );
                descriptorPool = createDescriptorPool(stack, device);
                descriptorSet = allocateDescriptorSet(stack, device, descriptorPool, descriptorSetLayout);
                updateDescriptors(
                        stack,
                        device,
                        descriptorSet,
                        topLevelAccelerationStructure,
                        outputImage,
                        sceneMaterialTable,
                        frameUniformBuffer
                );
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
                        frameUniformBuffer,
                        bootstrapReadbackBuffer,
                        shaderBindingTable.layout()
                );

                RtRayTracingPipeline result = new RtRayTracingPipeline(
                        device,
                        allocator,
                        descriptorSetLayout,
                        descriptorPool,
                        descriptorSet,
                        pipelineLayout,
                        pipeline,
                        topLevelAccelerationStructure.handle(),
                        sbtBuffer,
                        sbtBaseOffsetBytes,
                        outputImage,
                        frameUniformBuffer,
                        frameReadbackBuffer,
                        shaderBindingTable.layout(),
                        bootstrapReadback,
                        frameOutputConfig,
                        1,
                        BOOTSTRAP_OUTPUT_WIDTH,
                        BOOTSTRAP_OUTPUT_HEIGHT,
                        1,
                        frameDispatchIntervalByProperties(frameReadbackEnabled),
                        frameReadbackEnabled,
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL
                );
                descriptorSetLayout = 0L;
                descriptorPool = 0L;
                descriptorSet = 0L;
                pipelineLayout = 0L;
                pipeline = 0L;
                sbtBuffer = null;
                outputImage = null;
                frameUniformBuffer = null;
                frameReadbackBuffer = null;
                return result;
            } finally {
                if (frameReadbackBuffer != null) {
                    frameReadbackBuffer.close();
                }
                if (bootstrapReadbackBuffer != null) {
                    bootstrapReadbackBuffer.close();
                }
                if (outputImage != null) {
                    outputImage.close();
                }
                if (frameUniformBuffer != null) {
                    frameUniformBuffer.close();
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

    synchronized void bindWorldScene(
            RtAccelerationStructure topLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable,
            boolean materialBuffersChanged
    ) {
        Objects.requireNonNull(topLevelAccelerationStructure, "topLevelAccelerationStructure");
        Objects.requireNonNull(sceneMaterialTable, "sceneMaterialTable");
        if (closed) {
            throw new IllegalStateException("ray tracing pipeline is already closed");
        }
        if (boundTopLevelAccelerationStructure == topLevelAccelerationStructure.handle() && !materialBuffersChanged) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            updateSceneDescriptors(stack, device, descriptorSet, topLevelAccelerationStructure, sceneMaterialTable);
        }
        boundTopLevelAccelerationStructure = topLevelAccelerationStructure.handle();
    }

    synchronized RtFrameSnapshot dispatchFrameIfDue(
            RtCommandContext commandContext,
            top.ceroxe.mcvulkanrt.renderer.RendererFrameState frameState
    ) {
        Objects.requireNonNull(commandContext, "commandContext");
        Objects.requireNonNull(frameState, "frameState");
        if (closed) {
            throw new IllegalStateException("ray tracing pipeline is already closed");
        }

        observedFrameStates++;
        if (!frameState.valid()) {
            skippedUnavailableFrameStates++;
            return lastFrameReadback;
        }
        if ((observedFrameStates - 1L) % frameDispatchInterval != 0L) {
            skippedIntervalFrames++;
            return lastFrameReadback;
        }

        ensureFrameOutputResources(frameState);

        long dispatchStart = System.nanoTime();
        commandContext.submitOneTime((commandBuffer, commandStack) -> {
            recordFrameUniformUpload(commandBuffer, commandStack, frameUniformBuffer, frameState, outputImage, WORLD_MODE);
            if (outputImageLayout != VK10.VK_IMAGE_LAYOUT_GENERAL) {
                recordImageLayoutTransition(
                        commandBuffer,
                        commandStack,
                        outputImage.image(),
                        outputImageLayout,
                        VK10.VK_IMAGE_LAYOUT_GENERAL,
                        outputImageLayout == VK10.VK_IMAGE_LAYOUT_UNDEFINED ? 0 : VK10.VK_ACCESS_TRANSFER_READ_BIT,
                        VK10.VK_ACCESS_SHADER_WRITE_BIT,
                        outputImageLayout == VK10.VK_IMAGE_LAYOUT_UNDEFINED
                                ? VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT
                                : VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
                );
            }
            recordTraceRays(
                    commandBuffer,
                    commandStack,
                    pipelineLayout,
                    pipeline,
                    descriptorSet,
                    shaderBindingTableBuffer,
                    shaderBindingTableBaseOffsetBytes,
                    shaderBindingTableLayout,
                    outputImage.width(),
                    outputImage.height()
            );
            if (frameReadbackEnabled) {
                recordFrameReadback(commandBuffer, commandStack);
            }
        });
        outputImageLayout = frameReadbackEnabled
                ? VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL
                : VK10.VK_IMAGE_LAYOUT_GENERAL;

        frameDispatches++;
        if (frameReadbackEnabled) {
            lastFrameReadback = RtFrameSnapshot.capture(
                    frameReadbackBuffer.readBytes(),
                    outputImage.width(),
                    outputImage.height(),
                    frameState.sequence(),
                    RtSceneMaterialTable.missRgba8()
            );
        }
        recordFrameDispatchTelemetry(System.nanoTime() - dispatchStart);
        return lastFrameReadback;
    }

    synchronized RtFrameSnapshot latestFrameSnapshot() {
        return lastFrameReadback;
    }

    private void ensureFrameOutputResources(RendererFrameState frameState) {
        FrameOutputExtent desiredExtent = frameOutputConfig.resolve(frameState);
        if (outputImage.width() == desiredExtent.width() && outputImage.height() == desiredExtent.height()) {
            return;
        }

        RtGpuImage nextOutputImage = null;
        RtGpuBuffer nextReadbackBuffer = null;
        try {
            nextOutputImage = createOutputImage(device, allocator, desiredExtent.width(), desiredExtent.height());
            nextReadbackBuffer = createReadbackBuffer(device, allocator, desiredExtent.width(), desiredExtent.height());
            try (MemoryStack stack = MemoryStack.stackPush()) {
                updateOutputImageDescriptor(stack, device, descriptorSet, nextOutputImage);
            }

            RtGpuImage previousOutputImage = outputImage;
            RtGpuBuffer previousReadbackBuffer = frameReadbackBuffer;
            outputImage = nextOutputImage;
            frameReadbackBuffer = nextReadbackBuffer;
            outputImageLayout = VK10.VK_IMAGE_LAYOUT_UNDEFINED;
            lastFrameReadback = null;
            outputResourceReallocations++;
            nextOutputImage = null;
            nextReadbackBuffer = null;

            previousReadbackBuffer.close();
            previousOutputImage.close();
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            closeSuppressing(ex, nextReadbackBuffer);
            closeSuppressing(ex, nextOutputImage);
            throw ex;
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
                + ", sbtBaseOffset=" + shaderBindingTableBaseOffsetBytes
                + ", raygenOffset=" + shaderBindingTableLayout.raygen().offsetBytes()
                + ", missOffset=" + shaderBindingTableLayout.miss().offsetBytes()
                + ", hitOffset=" + shaderBindingTableLayout.hit().offsetBytes()
                + ", descriptorSet=0x" + Long.toHexString(descriptorSet)
                + ", tlasDescriptor=0x" + Long.toHexString(boundTopLevelAccelerationStructure)
                + ", bootstrapDispatches=" + bootstrapDispatches
                + ", bootstrapDispatch=" + bootstrapDispatchWidth + "x" + bootstrapDispatchHeight
                + ", frameDispatches=" + frameDispatches
                + ", observedFrameStates=" + observedFrameStates
                + ", skippedUnavailableFrameStates=" + skippedUnavailableFrameStates
                + ", skippedIntervalFrames=" + skippedIntervalFrames
                + ", frameDispatchInterval=" + frameDispatchInterval
                + ", frameReadbackEnabled=" + frameReadbackEnabled
                + ", outputResourceReallocations=" + outputResourceReallocations
                + ", outputImageLayout=" + imageLayoutName(outputImageLayout)
                + ", " + frameOutputConfig.summary("frameOutputConfig")
                + ", lastFrameDispatchMillis=" + lastFrameDispatchMillis
                + ", maxFrameDispatchMillis=" + maxFrameDispatchMillis
                + ", totalFrameDispatchMillis=" + totalFrameDispatchMillis
                + ", lastFrameReadback=" + (lastFrameReadback == null ? "none" : lastFrameReadback.asLogFragment())
                + ", " + bootstrapReadback.summary("bootstrapReadback")
                + ", " + outputImage.summary("rtOutputImage")
                + ", " + frameReadbackBuffer.summary("rtFrameReadbackBuffer")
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
        frameUniformBuffer.close();
        frameReadbackBuffer.close();
        outputImage.close();
    }

    private static long createDescriptorSetLayout(MemoryStack stack, VkDevice device) {
        VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(5, stack);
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
        bindings.get(2)
                .binding(SECTION_RECORDS_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .stageFlags(KHRRayTracingPipeline.VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR);
        bindings.get(3)
                .binding(FACE_RECORDS_BINDING)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .stageFlags(KHRRayTracingPipeline.VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR);
        bindings.get(4)
                .binding(FRAME_UNIFORMS_BINDING)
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
        VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(3, stack);
        poolSizes.get(0)
                .type(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                .descriptorCount(1);
        poolSizes.get(1)
                .type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                .descriptorCount(1);
        poolSizes.get(2)
                .type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(3);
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
            RtGpuImage outputImage,
            RtSceneMaterialTable sceneMaterialTable,
            RtGpuBuffer frameUniformBuffer
    ) {
        VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureInfo =
                accelerationStructureDescriptorInfo(stack, topLevelAccelerationStructure);

        VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
        imageInfo.get(0)
                .sampler(VK10.VK_NULL_HANDLE)
                .imageView(outputImage.imageView())
                .imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);

        VkDescriptorBufferInfo.Buffer bufferInfos = VkDescriptorBufferInfo.calloc(3, stack);
        bufferInfos.get(0)
                .buffer(sceneMaterialTable.sectionRecordBuffer())
                .offset(0L)
                .range(sceneMaterialTable.sectionRecordBufferBytes());
        bufferInfos.get(1)
                .buffer(sceneMaterialTable.faceRecordBuffer())
                .offset(0L)
                .range(sceneMaterialTable.faceRecordBufferBytes());
        bufferInfos.get(2)
                .buffer(frameUniformBuffer.buffer())
                .offset(0L)
                .range(FRAME_UNIFORM_BYTES);

        VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(5, stack);
        writeTopLevelAccelerationStructureDescriptor(writes.get(0), descriptorSet, accelerationStructureInfo);
        writes.get(1)
                .sType$Default()
                .dstSet(descriptorSet)
                .dstBinding(OUTPUT_BINDING)
                .dstArrayElement(0)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                .descriptorCount(1)
                .pImageInfo(imageInfo);
        writeStorageBufferDescriptor(
                writes.get(2),
                descriptorSet,
                SECTION_RECORDS_BINDING,
                bufferInfos.get(0)
        );
        writeStorageBufferDescriptor(
                writes.get(3),
                descriptorSet,
                FACE_RECORDS_BINDING,
                bufferInfos.get(1)
        );
        writeStorageBufferDescriptor(
                writes.get(4),
                descriptorSet,
                FRAME_UNIFORMS_BINDING,
                bufferInfos.get(2)
        );
        VK10.vkUpdateDescriptorSets(device, writes, null);
    }

    private static void updateOutputImageDescriptor(
            MemoryStack stack,
            VkDevice device,
            long descriptorSet,
            RtGpuImage outputImage
    ) {
        VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
        imageInfo.get(0)
                .sampler(VK10.VK_NULL_HANDLE)
                .imageView(outputImage.imageView())
                .imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);

        VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(1, stack);
        writes.get(0)
                .sType$Default()
                .dstSet(descriptorSet)
                .dstBinding(OUTPUT_BINDING)
                .dstArrayElement(0)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                .descriptorCount(1)
                .pImageInfo(imageInfo);
        VK10.vkUpdateDescriptorSets(device, writes, null);
    }

    private static void updateSceneDescriptors(
            MemoryStack stack,
            VkDevice device,
            long descriptorSet,
            RtAccelerationStructure topLevelAccelerationStructure,
            RtSceneMaterialTable sceneMaterialTable
    ) {
        VkWriteDescriptorSetAccelerationStructureKHR accelerationStructureInfo =
                accelerationStructureDescriptorInfo(stack, topLevelAccelerationStructure);

        VkDescriptorBufferInfo.Buffer bufferInfos = VkDescriptorBufferInfo.calloc(2, stack);
        bufferInfos.get(0)
                .buffer(sceneMaterialTable.sectionRecordBuffer())
                .offset(0L)
                .range(sceneMaterialTable.sectionRecordBufferBytes());
        bufferInfos.get(1)
                .buffer(sceneMaterialTable.faceRecordBuffer())
                .offset(0L)
                .range(sceneMaterialTable.faceRecordBufferBytes());

        VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
        writeTopLevelAccelerationStructureDescriptor(writes.get(0), descriptorSet, accelerationStructureInfo);
        writeStorageBufferDescriptor(writes.get(1), descriptorSet, SECTION_RECORDS_BINDING, bufferInfos.get(0));
        writeStorageBufferDescriptor(writes.get(2), descriptorSet, FACE_RECORDS_BINDING, bufferInfos.get(1));
        VK10.vkUpdateDescriptorSets(device, writes, null);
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

    private static void writeStorageBufferDescriptor(
            VkWriteDescriptorSet write,
            long descriptorSet,
            int binding,
            VkDescriptorBufferInfo bufferInfo
    ) {
        write
                .sType$Default()
                .dstSet(descriptorSet)
                .dstBinding(binding)
                .dstArrayElement(0)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .pBufferInfo(VkDescriptorBufferInfo.create(bufferInfo.address(), 1));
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

    private static RtGpuImage createOutputImage(VkDevice device, long allocator, int width, int height) {
        return RtGpuImage.createStorageImage(
                device,
                allocator,
                width,
                height,
                BOOTSTRAP_OUTPUT_FORMAT
        );
    }

    private static RtGpuBuffer createFrameUniformBuffer(VkDevice device, long allocator) {
        return RtGpuBuffer.createDeviceAddressBuffer(
                device,
                allocator,
                FRAME_UNIFORM_BYTES,
                VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
        );
    }

    private static RtGpuBuffer createReadbackBuffer(VkDevice device, long allocator, int width, int height) {
        return RtGpuBuffer.createHostVisibleBuffer(
                device,
                allocator,
                (long) width * height * Integer.BYTES,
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
            RtGpuBuffer frameUniformBuffer,
            RtGpuBuffer readbackBuffer,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout layout
    ) {
        commandContext.submitOneTime((commandBuffer, commandStack) -> {
            recordFrameUniformUpload(
                    commandBuffer,
                    commandStack,
                    frameUniformBuffer,
                    bootstrapFrameState(outputImage),
                    outputImage,
                    BOOTSTRAP_MODE
            );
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
            recordTraceRays(
                    commandBuffer,
                    commandStack,
                    pipelineLayout,
                    pipeline,
                    descriptorSet,
                    shaderBindingTableBuffer,
                    shaderBindingTableBaseOffsetBytes,
                    layout,
                    BOOTSTRAP_OUTPUT_WIDTH,
                    BOOTSTRAP_OUTPUT_HEIGHT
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
            recordImageToBufferCopy(
                    commandBuffer,
                    commandStack,
                    outputImage,
                    readbackBuffer.buffer(),
                    BOOTSTRAP_OUTPUT_WIDTH,
                    BOOTSTRAP_OUTPUT_HEIGHT
            );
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

    private void recordFrameReadback(VkCommandBuffer commandBuffer, MemoryStack commandStack) {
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
        recordImageToBufferCopy(
                commandBuffer,
                commandStack,
                outputImage,
                frameReadbackBuffer.buffer(),
                outputImage.width(),
                outputImage.height()
        );
        recordMemoryBarrier(
                commandBuffer,
                commandStack,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_ACCESS_HOST_READ_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK10.VK_PIPELINE_STAGE_HOST_BIT
        );
    }

    private static void recordTraceRays(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            long pipelineLayout,
            long pipeline,
            long descriptorSet,
            RtGpuBuffer shaderBindingTableBuffer,
            int shaderBindingTableBaseOffsetBytes,
            RtRayTracingPipelineProperties.ShaderBindingTableLayout layout,
            int width,
            int height
    ) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("trace dimensions must be positive");
        }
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
                stack.longs(descriptorSet),
                null
        );

        VkStridedDeviceAddressRegionKHR raygenRegion = sbtRegion(
                stack,
                shaderBindingTableBuffer,
                shaderBindingTableBaseOffsetBytes,
                layout,
                layout.raygen()
        );
        VkStridedDeviceAddressRegionKHR missRegion = sbtRegion(
                stack,
                shaderBindingTableBuffer,
                shaderBindingTableBaseOffsetBytes,
                layout,
                layout.miss()
        );
        VkStridedDeviceAddressRegionKHR hitRegion = sbtRegion(
                stack,
                shaderBindingTableBuffer,
                shaderBindingTableBaseOffsetBytes,
                layout,
                layout.hit()
        );
        VkStridedDeviceAddressRegionKHR callableRegion = VkStridedDeviceAddressRegionKHR.calloc(stack);

        KHRRayTracingPipeline.vkCmdTraceRaysKHR(
                commandBuffer,
                raygenRegion,
                missRegion,
                hitRegion,
                callableRegion,
                width,
                height,
                1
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
            long destinationBuffer,
            int copyWidth,
            int copyHeight
    ) {
        if (copyWidth <= 0 || copyHeight <= 0) {
            throw new IllegalArgumentException("copy dimensions must be positive");
        }
        if (copyWidth > sourceImage.width() || copyHeight > sourceImage.height()) {
            throw new IllegalArgumentException("copy dimensions exceed source image");
        }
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
                .width(copyWidth)
                .height(copyHeight)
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

    private static void recordFrameUniformUpload(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtGpuBuffer frameUniformBuffer,
            RendererFrameState frameState,
            RtGpuImage outputImage,
            int renderMode
    ) {
        Objects.requireNonNull(frameUniformBuffer, "frameUniformBuffer");
        Objects.requireNonNull(frameState, "frameState");
        Objects.requireNonNull(outputImage, "outputImage");
        byte[] uniforms = packFrameUniforms(frameState, outputImage.width(), outputImage.height(), renderMode);
        recordByteArrayUpload(commandBuffer, frameUniformBuffer.buffer(), 0L, uniforms);
        recordMemoryBarrier(
                commandBuffer,
                stack,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_ACCESS_SHADER_READ_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
        );
    }

    static byte[] packFrameUniforms(RendererFrameState frameState, int outputWidth, int outputHeight, int renderMode) {
        Objects.requireNonNull(frameState, "frameState");
        if (!frameState.valid()) {
            throw new IllegalArgumentException("frameState must be valid");
        }
        if (outputWidth <= 0 || outputHeight <= 0) {
            throw new IllegalArgumentException("output dimensions must be positive");
        }
        if (renderMode != WORLD_MODE && renderMode != BOOTSTRAP_MODE) {
            throw new IllegalArgumentException("unknown RT render mode: " + renderMode);
        }

        CameraBasis basis = CameraBasis.from(frameState.cameraYaw(), frameState.cameraPitch());
        float aspect = outputWidth / (float) outputHeight;
        float tanHalfFovX = reciprocalFinite(frameState.projection00(), aspect, "projection00");
        float tanHalfFovY = reciprocalFinite(frameState.projection11(), 1.0f, "projection11");

        ByteBuffer uniforms = ByteBuffer.allocate(FRAME_UNIFORM_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        putVec4(uniforms, (float) frameState.cameraX(), (float) frameState.cameraY(), (float) frameState.cameraZ(), 1.0f);
        putVec4(uniforms, basis.forwardX(), basis.forwardY(), basis.forwardZ(), tanHalfFovX);
        putVec4(uniforms, basis.rightX(), basis.rightY(), basis.rightZ(), tanHalfFovY);
        putVec4(uniforms, basis.upX(), basis.upY(), basis.upZ(), aspect);
        uniforms.putInt(outputWidth);
        uniforms.putInt(outputHeight);
        uniforms.putInt(renderMode);
        uniforms.putInt(0);
        uniforms.putLong(frameState.sequence());
        uniforms.putLong(0L);
        return uniforms.array();
    }

    private static RendererFrameState bootstrapFrameState(RtGpuImage outputImage) {
        return new RendererFrameState(
                0L,
                true,
                outputImage.width(),
                outputImage.height(),
                0.0D,
                0.0D,
                1.0D,
                0.0F,
                0.0F,
                1.0F,
                1.0F,
                1.0F,
                0.0F,
                -1.0F,
                0.0F,
                false,
                false
        );
    }

    private static void putVec4(ByteBuffer target, float x, float y, float z, float w) {
        target.putFloat(x);
        target.putFloat(y);
        target.putFloat(z);
        target.putFloat(w);
    }

    private static float reciprocalFinite(float value, float fallback, String name) {
        if (!Float.isFinite(value) || Math.abs(value) < 1.0e-6f) {
            return fallback;
        }
        float reciprocal = 1.0f / value;
        return Float.isFinite(reciprocal) ? reciprocal : fallback;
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

    private void recordFrameDispatchTelemetry(long elapsedNanos) {
        long elapsedMillis = elapsedNanos / 1_000_000L;
        lastFrameDispatchMillis = elapsedMillis;
        totalFrameDispatchMillis += elapsedMillis;
        maxFrameDispatchMillis = Math.max(maxFrameDispatchMillis, elapsedMillis);
    }

    private static int positiveIntProperty(String name, int defaultValue) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static int positiveOptionalIntProperty(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            int parsed = Integer.parseInt(value);
            return parsed > 0 ? parsed : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static FrameOutputConfig frameOutputConfigByProperties(boolean frameReadbackEnabled) {
        return frameOutputConfig(
                positiveOptionalIntProperty(FRAME_OUTPUT_WIDTH_PROPERTY),
                positiveOptionalIntProperty(FRAME_OUTPUT_HEIGHT_PROPERTY),
                positiveIntProperty(FRAME_OUTPUT_MAX_PIXELS_PROPERTY, DEFAULT_FRAME_MAX_PIXELS),
                frameReadbackEnabled
        );
    }

    static FrameOutputConfig frameOutputConfig(
            int configuredWidth,
            int configuredHeight,
            int maxPixels,
            boolean frameReadbackEnabled
    ) {
        if (configuredWidth < 0 || configuredHeight < 0) {
            throw new IllegalArgumentException("configured output dimensions must not be negative");
        }
        if (maxPixels <= 0) {
            throw new IllegalArgumentException("maxPixels must be positive");
        }

        int fixedWidth = configuredWidth;
        int fixedHeight = configuredHeight;
        if (fixedWidth > 0 && fixedHeight == 0) {
            fixedHeight = Math.max(1, Math.round(fixedWidth * (DEFAULT_FRAME_OUTPUT_HEIGHT / (float) DEFAULT_FRAME_OUTPUT_WIDTH)));
        } else if (fixedHeight > 0 && fixedWidth == 0) {
            fixedWidth = Math.max(1, Math.round(fixedHeight * (DEFAULT_FRAME_OUTPUT_WIDTH / (float) DEFAULT_FRAME_OUTPUT_HEIGHT)));
        }

        boolean fixed = fixedWidth > 0 && fixedHeight > 0;
        return new FrameOutputConfig(
                fixed ? fixedWidth : DEFAULT_FRAME_OUTPUT_WIDTH,
                fixed ? fixedHeight : DEFAULT_FRAME_OUTPUT_HEIGHT,
                maxPixels,
                frameReadbackEnabled && !fixed
        );
    }

    private static int frameDispatchIntervalByProperties(boolean frameReadbackEnabled) {
        int configuredInterval = positiveOptionalIntProperty(FRAME_DISPATCH_INTERVAL_PROPERTY);
        if (configuredInterval > 0) {
            return configuredInterval;
        }
        return frameReadbackEnabled ? PRESENTATION_FRAME_DISPATCH_INTERVAL : DEFAULT_FRAME_DISPATCH_INTERVAL;
    }

    static boolean shouldEnableFrameReadback(
            boolean explicitReadbackEnabled,
            boolean presentationEnabled,
            boolean renderReplacementEnabled
    ) {
        return explicitReadbackEnabled || presentationEnabled || renderReplacementEnabled;
    }

    private static boolean frameReadbackEnabledByProperties() {
        return shouldEnableFrameReadback(
                Boolean.getBoolean(FRAME_READBACK_ENABLED_PROPERTY),
                Boolean.getBoolean(RtPresentationBridge.ENABLED_PROPERTY),
                Boolean.getBoolean(RendererCore.RENDER_REPLACEMENT_ENABLED_PROPERTY)
        );
    }

    private static void closeSuppressing(Throwable failure, AutoCloseable resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception ex) {
            failure.addSuppressed(ex);
        }
    }

    private static String imageLayoutName(int layout) {
        return switch (layout) {
            case VK10.VK_IMAGE_LAYOUT_UNDEFINED -> "UNDEFINED";
            case VK10.VK_IMAGE_LAYOUT_GENERAL -> "GENERAL";
            case VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> "TRANSFER_SRC_OPTIMAL";
            default -> Integer.toString(layout);
        };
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

    record FrameOutputConfig(
            int baseWidth,
            int baseHeight,
            int maxPixels,
            boolean followsRenderTarget
    ) {
        FrameOutputConfig {
            if (baseWidth <= 0 || baseHeight <= 0) {
                throw new IllegalArgumentException("frame output base dimensions must be positive");
            }
            if (maxPixels <= 0) {
                throw new IllegalArgumentException("frame output maxPixels must be positive");
            }
        }

        FrameOutputExtent initialExtent() {
            return new FrameOutputExtent(baseWidth, baseHeight);
        }

        FrameOutputExtent resolve(RendererFrameState frameState) {
            Objects.requireNonNull(frameState, "frameState");
            if (!followsRenderTarget || !frameState.valid()) {
                return initialExtent();
            }
            return FrameOutputExtent.fitWithin(frameState.targetWidth(), frameState.targetHeight(), maxPixels);
        }

        String summary(String name) {
            return name
                    + "{base=" + baseWidth + "x" + baseHeight
                    + ", maxPixels=" + maxPixels
                    + ", followsRenderTarget=" + followsRenderTarget
                    + "}";
        }
    }

    record FrameOutputExtent(int width, int height) {
        FrameOutputExtent {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("frame output extent must be positive");
            }
        }

        static FrameOutputExtent fitWithin(int width, int height, int maxPixels) {
            if (maxPixels <= 0) {
                throw new IllegalArgumentException("maxPixels must be positive");
            }
            long pixels = (long) width * height;
            if (pixels <= 0L) {
                throw new IllegalArgumentException("frame output extent must be positive");
            }
            if (pixels <= maxPixels) {
                return new FrameOutputExtent(width, height);
            }

            double scale = Math.sqrt(maxPixels / (double) pixels);
            int scaledWidth = Math.max(1, (int) Math.floor(width * scale));
            int scaledHeight = Math.max(1, (int) Math.floor(height * scale));
            while ((long) scaledWidth * scaledHeight > maxPixels) {
                if (scaledWidth >= scaledHeight && scaledWidth > 1) {
                    scaledWidth--;
                } else if (scaledHeight > 1) {
                    scaledHeight--;
                } else {
                    break;
                }
            }
            return new FrameOutputExtent(scaledWidth, scaledHeight);
        }
    }

    private record CameraBasis(
            float forwardX,
            float forwardY,
            float forwardZ,
            float rightX,
            float rightY,
            float rightZ,
            float upX,
            float upY,
            float upZ
    ) {
        private static CameraBasis from(float yawDegrees, float pitchDegrees) {
            double yaw = Math.toRadians(yawDegrees);
            double pitch = Math.toRadians(pitchDegrees);
            float forwardX = (float) (-Math.sin(yaw) * Math.cos(pitch));
            float forwardY = (float) (-Math.sin(pitch));
            float forwardZ = (float) (Math.cos(yaw) * Math.cos(pitch));
            Vector3 forward = Vector3.normalized(forwardX, forwardY, forwardZ, 0.0f, 0.0f, 1.0f);
            Vector3 worldUp = new Vector3(0.0f, 1.0f, 0.0f);
            Vector3 right = Vector3.cross(forward, worldUp).normalizedOr(1.0f, 0.0f, 0.0f);
            Vector3 up = Vector3.cross(right, forward).normalizedOr(0.0f, 1.0f, 0.0f);
            return new CameraBasis(
                    forward.x(),
                    forward.y(),
                    forward.z(),
                    right.x(),
                    right.y(),
                    right.z(),
                    up.x(),
                    up.y(),
                    up.z()
            );
        }
    }

    private record Vector3(float x, float y, float z) {
        private static Vector3 normalized(float x, float y, float z, float fallbackX, float fallbackY, float fallbackZ) {
            return new Vector3(x, y, z).normalizedOr(fallbackX, fallbackY, fallbackZ);
        }

        private Vector3 normalizedOr(float fallbackX, float fallbackY, float fallbackZ) {
            float lengthSquared = x * x + y * y + z * z;
            if (!Float.isFinite(lengthSquared) || lengthSquared < 1.0e-12f) {
                return new Vector3(fallbackX, fallbackY, fallbackZ);
            }
            float inverseLength = (float) (1.0D / Math.sqrt(lengthSquared));
            return new Vector3(x * inverseLength, y * inverseLength, z * inverseLength);
        }

        private static Vector3 cross(Vector3 left, Vector3 right) {
            return new Vector3(
                    left.y * right.z - left.z * right.y,
                    left.z * right.x - left.x * right.z,
                    left.x * right.y - left.y * right.x
            );
        }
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

            int origin = RtFrameSnapshot.pixel(bytes, width, 0, 0);
            int centerX = width / 2;
            int centerY = height / 2;
            int center = RtFrameSnapshot.pixel(bytes, width, centerX, centerY);
            int last = RtFrameSnapshot.pixel(bytes, width, width - 1, height - 1);
            BootstrapReadback readback = new BootstrapReadback(origin, center, last, RtFrameSnapshot.checksum(bytes));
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

        private static int expectedPixel(int x, int y, int width, int height) {
            boolean bootstrapTriangleHit = x < width / 2;
            return bootstrapTriangleHit ? RtSceneMaterialTable.bootstrapHitRgba8() : RtSceneMaterialTable.missRgba8();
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

        private static String hex(int value) {
            return RtFrameSnapshot.hex(value);
        }

        private static String hex(long value) {
            return RtFrameSnapshot.hex(value);
        }
    }
}
