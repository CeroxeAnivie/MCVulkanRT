package top.ceroxe.mcvulkanrt.renderer.rt;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkDevice;

import java.nio.LongBuffer;
import java.util.Objects;

/**
 * VMA backed 2D image plus image view.
 *
 * <p>Image and buffer lifetimes intentionally stay separate. Vulkan images carry
 * layout state and view metadata that buffers do not have, and merging both
 * concepts into one wrapper would make later frame-resource ownership harder to
 * audit.</p>
 */
final class RtGpuImage implements AutoCloseable {
    private final VkDevice device;
    private final long allocator;
    private final long image;
    private final long allocation;
    private final long imageView;
    private final int width;
    private final int height;
    private final int format;
    private final int usageFlags;
    private boolean closed;

    private RtGpuImage(
            VkDevice device,
            long allocator,
            long image,
            long allocation,
            long imageView,
            int width,
            int height,
            int format,
            int usageFlags
    ) {
        this.device = Objects.requireNonNull(device, "device");
        this.allocator = allocator;
        this.image = image;
        this.allocation = allocation;
        this.imageView = imageView;
        this.width = width;
        this.height = height;
        this.format = format;
        this.usageFlags = usageFlags;
    }

    static RtGpuImage createStorageImage(
            VkDevice device,
            long allocator,
            int width,
            int height,
            int format
    ) {
        Objects.requireNonNull(device, "device");
        if (allocator == 0L) {
            throw new IllegalArgumentException("allocator must not be null");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("image dimensions must be positive");
        }

        int usageFlags = VK10.VK_IMAGE_USAGE_STORAGE_BIT | VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageCreateInfo = VkImageCreateInfo.calloc(stack)
                    .sType$Default()
                    .imageType(VK10.VK_IMAGE_TYPE_2D)
                    .format(format)
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK10.VK_IMAGE_TILING_OPTIMAL)
                    .usage(usageFlags)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
            imageCreateInfo.extent()
                    .width(width)
                    .height(height)
                    .depth(1);

            VmaAllocationCreateInfo allocationCreateInfo = VmaAllocationCreateInfo.calloc(stack)
                    .usage(Vma.VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);

            LongBuffer imageHandle = stack.longs(0L);
            PointerBuffer allocationHandle = stack.mallocPointer(1);
            checkVk(
                    Vma.vmaCreateImage(allocator, imageCreateInfo, allocationCreateInfo, imageHandle, allocationHandle, null),
                    "vmaCreateImage"
            );

            long image = imageHandle.get(0);
            long allocation = allocationHandle.get(0);
            try {
                long imageView = createImageView(stack, device, image, format);
                return new RtGpuImage(
                        device,
                        allocator,
                        image,
                        allocation,
                        imageView,
                        width,
                        height,
                        format,
                        usageFlags
                );
            } catch (RuntimeException | LinkageError | OutOfMemoryError ex) {
                Vma.vmaDestroyImage(allocator, image, allocation);
                throw ex;
            }
        }
    }

    long image() {
        return image;
    }

    long imageView() {
        return imageView;
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    int format() {
        return format;
    }

    long pixelBytes() {
        return (long) width * height * Integer.BYTES;
    }

    String summary(String name) {
        return name
                + "{image=0x" + Long.toHexString(image)
                + ", view=0x" + Long.toHexString(imageView)
                + ", allocation=0x" + Long.toHexString(allocation)
                + ", extent=" + width + "x" + height
                + ", format=" + format
                + ", usage=0x" + Integer.toHexString(usageFlags)
                + "}";
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        VK10.vkDestroyImageView(device, imageView, null);
        Vma.vmaDestroyImage(allocator, image, allocation);
    }

    private static long createImageView(MemoryStack stack, VkDevice device, long image, int format) {
        VkImageViewCreateInfo createInfo = VkImageViewCreateInfo.calloc(stack)
                .sType$Default()
                .image(image)
                .viewType(VK10.VK_IMAGE_VIEW_TYPE_2D)
                .format(format);
        createInfo.components()
                .r(VK10.VK_COMPONENT_SWIZZLE_IDENTITY)
                .g(VK10.VK_COMPONENT_SWIZZLE_IDENTITY)
                .b(VK10.VK_COMPONENT_SWIZZLE_IDENTITY)
                .a(VK10.VK_COMPONENT_SWIZZLE_IDENTITY);
        createInfo.subresourceRange()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0)
                .levelCount(1)
                .baseArrayLayer(0)
                .layerCount(1);

        LongBuffer imageViewHandle = stack.longs(0L);
        checkVk(VK10.vkCreateImageView(device, createInfo, null, imageViewHandle), "vkCreateImageView");
        return imageViewHandle.get(0);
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
            default -> Integer.toString(result);
        };
    }
}
