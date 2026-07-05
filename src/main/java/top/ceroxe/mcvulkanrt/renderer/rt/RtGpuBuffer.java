package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferDeviceAddressInfo;
import org.lwjgl.vulkan.VkDevice;

import java.nio.LongBuffer;
import java.util.Objects;

/**
 * VMA backed Vulkan buffer with an optional device address.
 *
 * <p>This wrapper owns both {@code VkBuffer} and {@code VmaAllocation}. It is
 * deliberately small because buffer role policy belongs to higher-level RT
 * resources: vertex staging, BLAS scratch, TLAS instances, and SBT records will
 * all need different usage flags but the same destroy discipline.</p>
 */
final class RtGpuBuffer implements AutoCloseable {
    private final VkDevice device;
    private final long allocator;
    private final long buffer;
    private final long allocation;
    private final long sizeBytes;
    private final int usageFlags;
    private final long deviceAddress;
    private boolean closed;

    private RtGpuBuffer(
            VkDevice device,
            long allocator,
            long buffer,
            long allocation,
            long sizeBytes,
            int usageFlags,
            long deviceAddress
    ) {
        this.device = Objects.requireNonNull(device, "device");
        this.allocator = allocator;
        this.buffer = buffer;
        this.allocation = allocation;
        this.sizeBytes = sizeBytes;
        this.usageFlags = usageFlags;
        this.deviceAddress = deviceAddress;
    }

    static RtGpuBuffer createDeviceAddressBuffer(
            VkDevice device,
            long allocator,
            long sizeBytes,
            int usageFlags
    ) {
        Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        if (sizeBytes <= 0L) {
            throw new IllegalArgumentException("buffer size must be positive");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo bufferCreateInfo = VkBufferCreateInfo.calloc(stack)
                    .sType$Default()
                    .size(sizeBytes)
                    .usage(usageFlags | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE);

            VmaAllocationCreateInfo allocationCreateInfo = VmaAllocationCreateInfo.calloc(stack)
                    .usage(Vma.VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);

            LongBuffer bufferHandle = stack.longs(0L);
            PointerBuffer allocationHandle = stack.mallocPointer(1);
            checkVk(
                    Vma.vmaCreateBuffer(allocator, bufferCreateInfo, allocationCreateInfo, bufferHandle, allocationHandle, null),
                    "vmaCreateBuffer"
            );

            long buffer = bufferHandle.get(0);
            long allocation = allocationHandle.get(0);
            try {
                long deviceAddress = queryDeviceAddress(stack, device, buffer);
                if (deviceAddress == 0L) {
                    throw new IllegalStateException("vkGetBufferDeviceAddress returned null for device-address buffer");
                }
                return new RtGpuBuffer(
                        device,
                        allocator,
                        buffer,
                        allocation,
                        sizeBytes,
                        usageFlags | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
                        deviceAddress
                );
            } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
                Vma.vmaDestroyBuffer(allocator, buffer, allocation);
                throw ex;
            }
        }
    }

    long sizeBytes() {
        return sizeBytes;
    }

    long deviceAddress() {
        return deviceAddress;
    }

    long buffer() {
        return buffer;
    }

    String summary(String name) {
        return name
                + "{buffer=0x" + Long.toHexString(buffer)
                + ", allocation=0x" + Long.toHexString(allocation)
                + ", size=" + sizeBytes
                + ", usage=0x" + Integer.toHexString(usageFlags)
                + ", deviceAddress=0x" + Long.toHexString(deviceAddress)
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        Vma.vmaDestroyBuffer(allocator, buffer, allocation);
    }

    private static long queryDeviceAddress(MemoryStack stack, VkDevice device, long buffer) {
        VkBufferDeviceAddressInfo addressInfo = VkBufferDeviceAddressInfo.calloc(stack)
                .sType$Default()
                .buffer(buffer);
        return VK12.vkGetBufferDeviceAddress(device, addressInfo);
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
            case VK10.VK_ERROR_FEATURE_NOT_PRESENT -> "VK_ERROR_FEATURE_NOT_PRESENT";
            default -> Integer.toString(result);
        };
    }
}
