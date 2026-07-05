package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureCreateInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureDeviceAddressInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkMemoryBarrier;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Objects;

/**
 * Vulkan acceleration structure wrapper.
 *
 * <p>这个类型只负责 acceleration structure handle 与 backing storage buffer 的
 * 生命周期。build input、scratch buffer 和提交策略属于构建过程的临时资源，不会被
 * 长期持有；这样后续 section BLAS cache 可以复用同一个所有权模型。</p>
 */
final class RtAccelerationStructure implements AutoCloseable {
    private static final int TRIANGLE_VERTEX_COUNT = 3;
    private static final int TRIANGLE_PRIMITIVE_COUNT = 1;
    private static final int POSITION_COMPONENTS = 3;
    private static final int POSITION_STRIDE_BYTES = POSITION_COMPONENTS * Float.BYTES;
    private static final long BOOTSTRAP_VERTEX_BYTES = (long) TRIANGLE_VERTEX_COUNT * POSITION_STRIDE_BYTES;
    private static final float[] BOOTSTRAP_TRIANGLE_POSITIONS = {
            0.0f, 0.0f, 0.0f,
            1.0f, 0.0f, 0.0f,
            0.0f, 1.0f, 0.0f
    };

    private final VkDevice device;
    private final RtGpuBuffer storageBuffer;
    private final long accelerationStructure;
    private final int type;
    private final long deviceAddress;
    private final long buildScratchBytes;
    private final int scratchAlignmentBytes;
    private boolean closed;

    private RtAccelerationStructure(
            VkDevice device,
            RtGpuBuffer storageBuffer,
            long accelerationStructure,
            int type,
            long deviceAddress,
            long buildScratchBytes,
            int scratchAlignmentBytes
    ) {
        this.device = Objects.requireNonNull(device, "device");
        this.storageBuffer = Objects.requireNonNull(storageBuffer, "storageBuffer");
        this.accelerationStructure = accelerationStructure;
        this.type = type;
        this.deviceAddress = deviceAddress;
        this.buildScratchBytes = buildScratchBytes;
        this.scratchAlignmentBytes = scratchAlignmentBytes;
    }

    static RtAccelerationStructure buildBootstrapTriangleBlas(
            VkDevice device,
            long allocator,
            RtCommandContext commandContext,
            int scratchAlignmentBytes
    ) {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(commandContext, "commandContext");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        if (scratchAlignmentBytes <= 0) {
            throw new IllegalArgumentException("scratchAlignmentBytes must be positive");
        }

        try (MemoryStack stack = MemoryStack.stackPush();
             RtGpuBuffer vertexBuffer = RtGpuBuffer.createDeviceAddressBuffer(
                     device,
                     allocator,
                     BOOTSTRAP_VERTEX_BYTES,
                     VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT
                             | KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR
             )) {
            VkAccelerationStructureGeometryKHR.Buffer geometry = bootstrapTriangleGeometry(stack, vertexBuffer);
            VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfoBuffer = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack);
            VkAccelerationStructureBuildGeometryInfoKHR buildInfo = buildInfoBuffer.get(0)
                    .sType$Default()
                    .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                    .flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                    .mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                    .pGeometries(geometry);

            IntBuffer maxPrimitiveCounts = stack.ints(TRIANGLE_PRIMITIVE_COUNT);
            VkAccelerationStructureBuildSizesInfoKHR buildSizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack)
                    .sType$Default();
            KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(
                    device,
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
                    buildInfo,
                    maxPrimitiveCounts,
                    buildSizes
            );
            validateBuildSizes(buildSizes);

            RtAccelerationStructure blas = createBottomLevel(
                    stack,
                    device,
                    allocator,
                    buildSizes.accelerationStructureSize(),
                    buildSizes.buildScratchSize(),
                    scratchAlignmentBytes
            );
            boolean built = false;
            try (RtGpuBuffer scratchBuffer = RtGpuBuffer.createDeviceAddressBuffer(
                    device,
                    allocator,
                    scratchBufferBytes(buildSizes.buildScratchSize(), scratchAlignmentBytes),
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
            )) {
                long scratchAddress = alignedScratchAddress(scratchBuffer, scratchAlignmentBytes, buildSizes.buildScratchSize());
                buildInfo.dstAccelerationStructure(blas.accelerationStructure)
                        .scratchData(scratch -> scratch.deviceAddress(scratchAddress));

                VkAccelerationStructureBuildRangeInfoKHR.Buffer rangeInfo = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack);
                rangeInfo.get(0)
                        .primitiveCount(TRIANGLE_PRIMITIVE_COUNT)
                        .primitiveOffset(0)
                        .firstVertex(0)
                        .transformOffset(0);
                PointerBuffer rangeInfoPointers = stack.pointers(rangeInfo.get(0).address());

                commandContext.submitOneTime((commandBuffer, commandStack) ->
                        recordBootstrapBlasBuild(commandBuffer, commandStack, vertexBuffer, buildInfoBuffer, rangeInfoPointers)
                );
                built = true;
                return blas;
            } finally {
                if (!built) {
                    blas.close();
                }
            }
        }
    }

    long deviceAddress() {
        return deviceAddress;
    }

    String summary(String name) {
        return name
                + "{handle=0x" + Long.toHexString(accelerationStructure)
                + ", type=" + typeName(type)
                + ", storageBytes=" + storageBuffer.sizeBytes()
                + ", buildScratchBytes=" + buildScratchBytes
                + ", scratchAlign=" + scratchAlignmentBytes
                + ", deviceAddress=0x" + Long.toHexString(deviceAddress)
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(device, accelerationStructure, null);
        storageBuffer.close();
    }

    private static VkAccelerationStructureGeometryKHR.Buffer bootstrapTriangleGeometry(
            MemoryStack stack,
            RtGpuBuffer vertexBuffer
    ) {
        VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack);
        geometry.get(0)
                .sType$Default()
                .geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_TRIANGLES_KHR)
                .geometry(data -> data.triangles(triangles -> triangles
                        .sType$Default()
                        .vertexFormat(VK10.VK_FORMAT_R32G32B32_SFLOAT)
                        .vertexData(address -> address.deviceAddress(vertexBuffer.deviceAddress()))
                        .vertexStride(POSITION_STRIDE_BYTES)
                        .maxVertex(TRIANGLE_VERTEX_COUNT - 1)
                        .indexType(KHRAccelerationStructure.VK_INDEX_TYPE_NONE_KHR)
                        .indexData(address -> address.deviceAddress(0L))
                        .transformData(address -> address.deviceAddress(0L))))
                .flags(KHRAccelerationStructure.VK_GEOMETRY_OPAQUE_BIT_KHR);
        return geometry;
    }

    private static RtAccelerationStructure createBottomLevel(
            MemoryStack stack,
            VkDevice device,
            long allocator,
            long storageBytes,
            long buildScratchBytes,
            int scratchAlignmentBytes
    ) {
        RtGpuBuffer storageBuffer = RtGpuBuffer.createDeviceAddressBuffer(
                device,
                allocator,
                storageBytes,
                KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR
        );
        long handle = 0L;
        try {
            VkAccelerationStructureCreateInfoKHR createInfo = VkAccelerationStructureCreateInfoKHR.calloc(stack)
                    .sType$Default()
                    .buffer(storageBuffer.buffer())
                    .offset(0L)
                    .size(storageBytes)
                    .type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR);

            LongBuffer handleBuffer = stack.longs(0L);
            checkVk(
                    KHRAccelerationStructure.vkCreateAccelerationStructureKHR(device, createInfo, null, handleBuffer),
                    "vkCreateAccelerationStructureKHR"
            );
            handle = handleBuffer.get(0);

            long deviceAddress = queryDeviceAddress(stack, device, handle);
            if (deviceAddress == 0L) {
                throw new IllegalStateException("vkGetAccelerationStructureDeviceAddressKHR returned null for bootstrap BLAS");
            }

            return new RtAccelerationStructure(
                    device,
                    storageBuffer,
                    handle,
                    KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR,
                    deviceAddress,
                    buildScratchBytes,
                    scratchAlignmentBytes
            );
        } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
            if (handle != 0L) {
                KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(device, handle, null);
            }
            storageBuffer.close();
            throw ex;
        }
    }

    private static void recordBootstrapBlasBuild(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtGpuBuffer vertexBuffer,
            VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfo,
            PointerBuffer rangeInfoPointers
    ) {
        VK10.vkCmdUpdateBuffer(commandBuffer, vertexBuffer.buffer(), 0L, BOOTSTRAP_TRIANGLE_POSITIONS);

        VkMemoryBarrier.Buffer uploadBarrier = VkMemoryBarrier.calloc(1, stack);
        uploadBarrier.get(0)
                .sType$Default()
                .srcAccessMask(VK10.VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
        VK10.vkCmdPipelineBarrier(
                commandBuffer,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                0,
                uploadBarrier,
                null,
                null
        );

        KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(commandBuffer, buildInfo, rangeInfoPointers);

        VkMemoryBarrier.Buffer buildBarrier = VkMemoryBarrier.calloc(1, stack);
        buildBarrier.get(0)
                .sType$Default()
                .srcAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
                .dstAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
        VK10.vkCmdPipelineBarrier(
                commandBuffer,
                KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                0,
                buildBarrier,
                null,
                null
        );
    }

    private static long queryDeviceAddress(MemoryStack stack, VkDevice device, long accelerationStructure) {
        VkAccelerationStructureDeviceAddressInfoKHR addressInfo = VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack)
                .sType$Default()
                .accelerationStructure(accelerationStructure);
        return KHRAccelerationStructure.vkGetAccelerationStructureDeviceAddressKHR(device, addressInfo);
    }

    private static long scratchBufferBytes(long buildScratchBytes, int scratchAlignmentBytes) {
        return checkedAdd(buildScratchBytes, scratchAlignmentBytes);
    }

    private static long alignedScratchAddress(
            RtGpuBuffer scratchBuffer,
            int scratchAlignmentBytes,
            long buildScratchBytes
    ) {
        long base = scratchBuffer.deviceAddress();
        long aligned = alignUp(base, scratchAlignmentBytes);
        long padding = aligned - base;
        if (padding < 0L || checkedAdd(padding, buildScratchBytes) > scratchBuffer.sizeBytes()) {
            throw new IllegalStateException("aligned scratch range exceeds scratch buffer");
        }
        return aligned;
    }

    private static long alignUp(long value, int alignment) {
        long remainder = value % alignment;
        if (remainder == 0L) {
            return value;
        }
        return checkedAdd(value, alignment - remainder);
    }

    private static long checkedAdd(long left, long right) {
        long result = left + right;
        if (((left ^ result) & (right ^ result)) < 0L) {
            throw new IllegalArgumentException("size overflow");
        }
        return result;
    }

    private static void validateBuildSizes(VkAccelerationStructureBuildSizesInfoKHR buildSizes) {
        if (buildSizes.accelerationStructureSize() <= 0L) {
            throw new IllegalStateException("acceleration structure build size must be positive");
        }
        if (buildSizes.buildScratchSize() <= 0L) {
            throw new IllegalStateException("acceleration structure scratch size must be positive");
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
            case VK10.VK_ERROR_DEVICE_LOST -> "VK_ERROR_DEVICE_LOST";
            case VK10.VK_ERROR_INITIALIZATION_FAILED -> "VK_ERROR_INITIALIZATION_FAILED";
            default -> Integer.toString(result);
        };
    }

    private static String typeName(int type) {
        return switch (type) {
            case KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR -> "bottomLevel";
            case KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR -> "topLevel";
            default -> Integer.toString(type);
        };
    }
}
