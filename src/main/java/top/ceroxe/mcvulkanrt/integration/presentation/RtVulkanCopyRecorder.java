package top.ceroxe.mcvulkanrt.integration.presentation;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageSubresourceRange;

/** Records one external-image-to-swapchain copy without owning submission or lease lifetime. */
final class RtVulkanCopyRecorder {
    private static final long TRANSFER_STAGE = VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;

    private RtVulkanCopyRecorder() {
    }

    static void record(
            VkCommandBuffer commandBuffer,
            RtVulkanImportedImage source,
            long destinationImage,
            int destinationFormat,
            int destinationWidth,
            int destinationHeight,
            int consumerQueueFamilyIndex
    ) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            checkVk(VK10.vkBeginCommandBuffer(
                    commandBuffer,
                    VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                            .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)
            ), "vkBeginCommandBuffer.presentation");

            VkImageMemoryBarrier2.Buffer before = VkImageMemoryBarrier2.calloc(2, stack);
            imageBarrier(
                    before, 0, source.image(), VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, 0L,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT, 0L, TRANSFER_STAGE,
                    VK11.VK_QUEUE_FAMILY_EXTERNAL, consumerQueueFamilyIndex
            );
            imageBarrier(
                    before, 1, destinationImage, VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0L,
                    VK10.VK_ACCESS_TRANSFER_WRITE_BIT, 0L, TRANSFER_STAGE,
                    VK10.VK_QUEUE_FAMILY_IGNORED, VK10.VK_QUEUE_FAMILY_IGNORED
            );
            pipelineBarrier(commandBuffer, stack, before);

            if (canCopyDirect(
                    source.format(), source.width(), source.height(),
                    destinationFormat, destinationWidth, destinationHeight
            )) {
                recordCopy(commandBuffer, stack, source, destinationImage);
            } else {
                recordBlit(
                        commandBuffer, stack, source, destinationImage,
                        destinationWidth, destinationHeight
                );
            }

            VkImageMemoryBarrier2.Buffer after = VkImageMemoryBarrier2.calloc(2, stack);
            imageBarrier(
                    after, 0, destinationImage, VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                    VK10.VK_ACCESS_TRANSFER_WRITE_BIT, 0L,
                    TRANSFER_STAGE, 0L,
                    VK10.VK_QUEUE_FAMILY_IGNORED, VK10.VK_QUEUE_FAMILY_IGNORED
            );
            imageBarrier(
                    after, 1, source.image(), VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT, 0L,
                    TRANSFER_STAGE, 0L,
                    consumerQueueFamilyIndex, VK11.VK_QUEUE_FAMILY_EXTERNAL
            );
            pipelineBarrier(commandBuffer, stack, after);
            checkVk(VK10.vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer.presentation");
        }
    }

    private static void recordCopy(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtVulkanImportedImage source,
            long destinationImage
    ) {
        VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
        region.srcSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0).baseArrayLayer(0).layerCount(1);
        region.dstSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0).baseArrayLayer(0).layerCount(1);
        region.extent().set(source.width(), source.height(), 1);
        VK10.vkCmdCopyImage(
                commandBuffer,
                source.image(), VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                destinationImage, VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                region
        );
    }

    private static void recordBlit(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtVulkanImportedImage source,
            long destinationImage,
            int destinationWidth,
            int destinationHeight
    ) {
        VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
        region.srcSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0).baseArrayLayer(0).layerCount(1);
        region.srcOffsets(0).set(0, 0, 0);
        region.srcOffsets(1).set(source.width(), source.height(), 1);
        region.dstSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0).baseArrayLayer(0).layerCount(1);
        region.dstOffsets(0).set(0, 0, 0);
        region.dstOffsets(1).set(destinationWidth, destinationHeight, 1);
        VK10.vkCmdBlitImage(
                commandBuffer,
                source.image(), VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                destinationImage, VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                region,
                source.width() == destinationWidth && source.height() == destinationHeight
                        ? VK10.VK_FILTER_NEAREST : VK10.VK_FILTER_LINEAR
        );
    }

    private static void imageBarrier(
            VkImageMemoryBarrier2.Buffer barriers,
            int index,
            long image,
            int oldLayout,
            int newLayout,
            long sourceAccess,
            long destinationAccess,
            long sourceStage,
            long destinationStage,
            int sourceQueueFamily,
            int destinationQueueFamily
    ) {
        barriers.position(index).sType$Default()
                .srcStageMask(sourceStage)
                .srcAccessMask(sourceAccess)
                .dstStageMask(destinationStage)
                .dstAccessMask(destinationAccess)
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .srcQueueFamilyIndex(sourceQueueFamily)
                .dstQueueFamilyIndex(destinationQueueFamily)
                .image(image);
        VkImageSubresourceRange range = barriers.subresourceRange();
        range.aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
    }

    private static void pipelineBarrier(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            VkImageMemoryBarrier2.Buffer barriers
    ) {
        barriers.position(0);
        VkDependencyInfo dependency = VkDependencyInfo.calloc(stack)
                .sType$Default()
                .pImageMemoryBarriers(barriers);
        KHRSynchronization2.vkCmdPipelineBarrier2KHR(commandBuffer, dependency);
    }

    static boolean canCopyDirect(
            int sourceFormat,
            int sourceWidth,
            int sourceHeight,
            int destinationFormat,
            int destinationWidth,
            int destinationHeight
    ) {
        return sourceFormat == destinationFormat
                && sourceWidth == destinationWidth
                && sourceHeight == destinationHeight;
    }

    private static void checkVk(int result, String operation) {
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with VkResult " + result);
        }
    }
}
