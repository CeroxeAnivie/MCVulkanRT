package top.ceroxe.mcvulkanrt.integration.presentation;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkExternalMemoryImageCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImportMemoryWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryDedicatedAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import top.ceroxe.rt.renderer.api.interop.vulkan.GpuFrameLease;

import java.nio.LongBuffer;

/** Cached imported image/allocation keyed by the API's renderer-lifetime resource identity. */
final class RtVulkanImportedImage implements AutoCloseable {
    static final int MEMORY_HANDLE_TYPE = VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT;

    private final VkDevice device;
    private final long resourceId;
    private final Signature signature;
    private long image;
    private long memory;
    private int inFlightUses;

    private RtVulkanImportedImage(
            VkDevice device,
            long resourceId,
            Signature signature,
            long image,
            long memory
    ) {
        this.device = device;
        this.resourceId = resourceId;
        this.signature = signature;
        this.image = image;
        this.memory = memory;
    }

    static RtVulkanImportedImage importLease(VkDevice device, GpuFrameLease lease) {
        GpuFrameLease.FrameDescriptor descriptor = lease.descriptor();
        requireImportable(descriptor);
        GpuFrameLease.ExportedNativeHandle<GpuFrameLease.VulkanMemoryHandleType> owner =
                lease.memoryHandle();
        if (owner.handleType().value() != MEMORY_HANDLE_TYPE) {
            throw new UnsupportedOperationException("G10 requires OPAQUE_WIN32 frame memory");
        }
        if (owner.importDisposition() != GpuFrameLease.ImportDisposition.CALLER_RETAINS_HANDLE) {
            throw new UnsupportedOperationException("OPAQUE_WIN32 frame memory must remain caller-owned");
        }
        long win32Handle = owner.value();
        if (!RtWin32Handle.valid(win32Handle)) {
            throw new IllegalArgumentException("frame lease contains an invalid Win32 memory handle");
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkExternalMemoryImageCreateInfo external = VkExternalMemoryImageCreateInfo.calloc(stack)
                    .sType$Default()
                    .handleTypes(owner.handleType().value());
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType$Default()
                    .pNext(external.address())
                    .flags(descriptor.imageCreateFlags().value())
                    .imageType(descriptor.imageType().value())
                    .format(descriptor.format().value())
                    .mipLevels(descriptor.mipLevels())
                    .arrayLayers(descriptor.arrayLayers())
                    .samples(descriptor.sampleCount().value())
                    .tiling(descriptor.imageTiling().value())
                    .usage(descriptor.imageUsage().value())
                    .sharingMode(descriptor.sharingMode().value())
                    .initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().set(descriptor.width(), descriptor.height(), 1);

            LongBuffer imageResult = stack.longs(0L);
            checkVk(VK10.vkCreateImage(device, imageInfo, null, imageResult), "vkCreateImage.importedFrame");
            long image = imageResult.get(0);
            long memory = 0L;
            try {
                VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
                VK10.vkGetImageMemoryRequirements(device, image, requirements);
                int memoryTypeIndex = descriptor.memoryTypeIndex();
                if (memoryTypeIndex >= Integer.SIZE
                        || (requirements.memoryTypeBits() & (1 << memoryTypeIndex)) == 0) {
                    throw new IllegalStateException("producer memory type is incompatible with imported image");
                }
                if (descriptor.allocationOffset() % requirements.alignment() != 0L
                        || descriptor.allocationSize() - descriptor.allocationOffset()
                        < requirements.size()) {
                    throw new IllegalStateException("producer allocation cannot satisfy imported image requirements");
                }

                VkImportMemoryWin32HandleInfoKHR importInfo =
                        VkImportMemoryWin32HandleInfoKHR.calloc(stack)
                                .sType$Default()
                                .handleType(owner.handleType().value())
                                .handle(win32Handle);
                VkMemoryAllocateInfo allocation = VkMemoryAllocateInfo.calloc(stack)
                        .sType$Default()
                        .allocationSize(descriptor.allocationSize())
                        .memoryTypeIndex(memoryTypeIndex);
                if (descriptor.dedicatedAllocation()) {
                    VkMemoryDedicatedAllocateInfo dedicated = VkMemoryDedicatedAllocateInfo.calloc(stack)
                            .sType$Default()
                            .image(image)
                            .buffer(VK10.VK_NULL_HANDLE);
                    importInfo.pNext(dedicated.address());
                }
                allocation.pNext(importInfo.address());
                LongBuffer memoryResult = stack.longs(0L);
                checkVk(VK10.vkAllocateMemory(device, allocation, null, memoryResult),
                        "vkAllocateMemory.importedFrame");
                memory = memoryResult.get(0);
                checkVk(VK10.vkBindImageMemory(
                        device, image, memory, descriptor.allocationOffset()
                ), "vkBindImageMemory.importedFrame");
                if (!owner.markImported()) {
                    throw new IllegalStateException("fresh frame memory handle was already imported");
                }
                RtVulkanImportedImage result = new RtVulkanImportedImage(
                        device, descriptor.resourceId(), Signature.from(descriptor), image, memory
                );
                image = 0L;
                memory = 0L;
                return result;
            } finally {
                if (memory != 0L) VK10.vkFreeMemory(device, memory, null);
                if (image != 0L) VK10.vkDestroyImage(device, image, null);
            }
        }
    }

    private static void requireImportable(GpuFrameLease.FrameDescriptor descriptor) {
        if (descriptor.imageType().value() != VK10.VK_IMAGE_TYPE_2D
                || descriptor.imageTiling().value() != VK10.VK_IMAGE_TILING_OPTIMAL
                || descriptor.sampleCount().value() != VK10.VK_SAMPLE_COUNT_1_BIT
                || descriptor.sharingMode().value() != VK10.VK_SHARING_MODE_EXCLUSIVE
                || descriptor.imageLayout().value() != VK10.VK_IMAGE_LAYOUT_GENERAL
                || descriptor.mipLevels() != 1 || descriptor.arrayLayers() != 1) {
            throw new UnsupportedOperationException("G10 requires the canonical 2D external-frame contract");
        }
        if ((descriptor.imageUsage().value() & VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT) == 0) {
            throw new UnsupportedOperationException("G10 requires TRANSFER_SRC frame usage");
        }
    }

    boolean matches(GpuFrameLease.FrameDescriptor descriptor) {
        return resourceId == descriptor.resourceId() && signature.equals(Signature.from(descriptor));
    }

    long image() {
        if (image == 0L) throw new IllegalStateException("imported frame image is closed");
        return image;
    }

    int width() {
        return signature.width;
    }

    int height() {
        return signature.height;
    }

    int format() {
        return signature.format;
    }

    void retainGpuUse() {
        inFlightUses = Math.incrementExact(inFlightUses);
    }

    void releaseGpuUse() {
        if (inFlightUses <= 0) throw new IllegalStateException("imported image use count underflow");
        inFlightUses--;
    }

    boolean unused() {
        return inFlightUses == 0;
    }

    @Override
    public void close() {
        if (inFlightUses != 0) {
            throw new IllegalStateException("cannot close imported image with GPU work in flight");
        }
        if (image != 0L) VK10.vkDestroyImage(device, image, null);
        image = 0L;
        if (memory != 0L) VK10.vkFreeMemory(device, memory, null);
        memory = 0L;
    }

    private static void checkVk(int result, String operation) {
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with VkResult " + result);
        }
    }

    private record Signature(
            int width,
            int height,
            int format,
            int imageType,
            int tiling,
            int usage,
            int flags,
            int mipLevels,
            int arrayLayers,
            int sampleCount,
            int sharingMode,
            int producerQueueFamily,
            int memoryTypeIndex,
            long allocationSize,
            long allocationOffset,
            boolean dedicated
    ) {
        static Signature from(GpuFrameLease.FrameDescriptor value) {
            return new Signature(
                    value.width(), value.height(), value.format().value(), value.imageType().value(),
                    value.imageTiling().value(), value.imageUsage().value(),
                    value.imageCreateFlags().value(), value.mipLevels(), value.arrayLayers(),
                    value.sampleCount().value(), value.sharingMode().value(),
                    value.producerQueueFamily().value(), value.memoryTypeIndex(),
                    value.allocationSize(), value.allocationOffset(), value.dedicatedAllocation()
            );
        }
    }
}
