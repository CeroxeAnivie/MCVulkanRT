package top.ceroxe.mcvulkanrt.renderer.presentation;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.CommandEncoderBackend;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vulkan.VulkanCommandEncoder;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRRayTracingPipeline;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import top.ceroxe.mcvulkanrt.mixin.accessor.CommandEncoderAccessor;
import top.ceroxe.mcvulkanrt.mixin.accessor.VulkanCommandEncoderAccessor;
import top.ceroxe.mcvulkanrt.mixin.accessor.VulkanGpuTextureAccessor;
import top.ceroxe.mcvulkanrt.renderer.rt.device.MinecraftVulkanDeviceRegistry;
import top.ceroxe.mcvulkanrt.renderer.rt.runtime.RtCore;

import java.util.Objects;

/**
 * Records the host-specific Vulkan copy from a renderer-core shared image into Minecraft's
 * current main render target.
 *
 * <p>The renderer core deliberately knows nothing about Minecraft command encoders or render
 * targets. This adapter validates that the producer, encoder, and destination all belong to the
 * logical device borrowed during Minecraft's Vulkan bootstrap, then appends the copy to
 * Minecraft's already-open frame submission. No second queue submit, external-memory import, or
 * CPU readback is introduced.</p>
 */
final class MinecraftVulkanSharedImagePresenter {
    private MinecraftVulkanSharedImagePresenter() {
    }

    static Result present(RenderTarget mainTarget, RtCore.SharedFrameImage sharedImage, RtCore rtCore) {
        Objects.requireNonNull(mainTarget, "mainTarget");
        Objects.requireNonNull(sharedImage, "sharedImage");
        Objects.requireNonNull(rtCore, "rtCore");

        if (!(mainTarget.getColorTexture() instanceof VulkanGpuTexture target)) {
            return Result.notApplicable();
        }
        if (sharedImage.width() <= 0 || sharedImage.height() <= 0
                || target.getWidth(0) <= 0 || target.getHeight(0) <= 0) {
            return Result.failed("invalidSourceOrTargetExtent");
        }
        if (sharedImage.vulkanFormat() != VK10.VK_FORMAT_R8G8B8A8_UNORM
                || target.getFormat() != GpuFormat.RGBA8_UNORM) {
            return Result.failed("unsupportedSourceOrTargetFormat");
        }
        if ((target.usage() & com.mojang.blaze3d.textures.GpuTexture.USAGE_COPY_DST) == 0) {
            return Result.failed("minecraftTargetMissingCopyDestinationUsage");
        }

        try {
            CommandEncoder minecraftEncoder = RenderSystem.getDevice().createCommandEncoder();
            CommandEncoderBackend backend =
                    ((CommandEncoderAccessor) (Object) minecraftEncoder).mcvulkanrt$backend();
            if (!(backend instanceof VulkanCommandEncoder encoder)) {
                return Result.failed("minecraftCommandEncoderIsNotVulkan");
            }

            VulkanCommandEncoderAccessor encoderAccess =
                    (VulkanCommandEncoderAccessor) (Object) encoder;
            VulkanDevice encoderDevice = encoderAccess.mcvulkanrt$device();
            VulkanDevice targetDevice = ((VulkanGpuTextureAccessor) (Object) target).mcvulkanrt$device();
            long rendererDevice = MinecraftVulkanDeviceRegistry.requireBorrowedDevice().device().address();
            if (encoderDevice.vkDevice().address() != rendererDevice
                    || targetDevice.vkDevice().address() != rendererDevice) {
                return Result.failed("vulkanLogicalDeviceMismatch");
            }

            VkCommandBuffer commandBuffer = encoderAccess.mcvulkanrt$currentCommandBuffer();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                recordBlit(commandBuffer, stack, sharedImage, target);
            }
            if (!rtCore.acknowledgeSharedFramePresented(
                    sharedImage.frameStateSequence(),
                    sharedImage.vulkanImage()
            )) {
                return Result.failed("sharedFramePresentationAcknowledgementRejected");
            }
            return Result.presented(target.getWidth(0), target.getHeight(0));
        } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
            return Result.failed(failure.getClass().getSimpleName() + ": "
                    + Objects.toString(failure.getMessage(), ""));
        }
    }

    private static void recordBlit(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            RtCore.SharedFrameImage source,
            VulkanGpuTexture target
    ) {
        int sourceLayout = source.vulkanImageLayout();
        if (sourceLayout == VK10.VK_IMAGE_LAYOUT_GENERAL) {
            recordLayoutTransition(
                    commandBuffer,
                    stack,
                    source.vulkanImage(),
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
            );
        } else if (sourceLayout != VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
            throw new IllegalArgumentException("unsupported shared frame image layout: " + sourceLayout);
        }

        recordLayoutTransition(
                commandBuffer,
                stack,
                target.vkImage(),
                VK10.VK_IMAGE_LAYOUT_GENERAL,
                VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK10.VK_ACCESS_MEMORY_WRITE_BIT,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
        );

        VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
        region.get(0).srcSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        region.get(0).srcOffsets(0).set(0, 0, 0);
        region.get(0).srcOffsets(1).set(source.width(), source.height(), 1);
        region.get(0).dstSubresource()
                .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(0)
                .baseArrayLayer(0)
                .layerCount(1);
        /*
         * Minecraft's later main-target to swapchain blit flips Y. Mirror that destination map
         * here so the renderer's top row remains the displayed top row after both operations.
         */
        region.get(0).dstOffsets(0).set(0, target.getHeight(0), 0);
        region.get(0).dstOffsets(1).set(target.getWidth(0), 0, 1);
        VK10.vkCmdBlitImage(
                commandBuffer,
                source.vulkanImage(),
                VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                target.vkImage(),
                VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                region,
                VK10.VK_FILTER_NEAREST
        );

        recordLayoutTransition(
                commandBuffer,
                stack,
                target.vkImage(),
                VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                VK10.VK_IMAGE_LAYOUT_GENERAL,
                VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT
        );
        if (sourceLayout == VK10.VK_IMAGE_LAYOUT_GENERAL) {
            recordLayoutTransition(
                    commandBuffer,
                    stack,
                    source.vulkanImage(),
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK10.VK_IMAGE_LAYOUT_GENERAL,
                    VK10.VK_ACCESS_TRANSFER_READ_BIT,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    KHRRayTracingPipeline.VK_PIPELINE_STAGE_RAY_TRACING_SHADER_BIT_KHR
            );
        }
    }

    private static void recordLayoutTransition(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            long image,
            int oldLayout,
            int newLayout,
            int sourceAccess,
            int destinationAccess,
            int sourceStage,
            int destinationStage
    ) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0)
                .sType$Default()
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .srcAccessMask(sourceAccess)
                .dstAccessMask(destinationAccess)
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
                sourceStage,
                destinationStage,
                0,
                null,
                null,
                barrier
        );
    }

    enum Outcome {
        NOT_APPLICABLE,
        PRESENTED,
        FAILED
    }

    record Result(Outcome outcome, String reason, int targetWidth, int targetHeight) {
        Result {
            outcome = Objects.requireNonNull(outcome, "outcome");
            reason = Objects.requireNonNull(reason, "reason");
            if (targetWidth < 0 || targetHeight < 0) {
                throw new IllegalArgumentException("target dimensions must not be negative");
            }
        }

        static Result notApplicable() {
            return new Result(Outcome.NOT_APPLICABLE, "minecraftTargetIsNotVulkan", 0, 0);
        }

        static Result presented(int targetWidth, int targetHeight) {
            return new Result(Outcome.PRESENTED, "ready", targetWidth, targetHeight);
        }

        static Result failed(String reason) {
            return new Result(Outcome.FAILED, reason, 0, 0);
        }
    }
}
