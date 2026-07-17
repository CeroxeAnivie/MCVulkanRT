package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.systems.GpuSurface;
import com.mojang.blaze3d.systems.SurfaceException;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuSurface;
import it.unimi.dsi.fastutil.longs.LongList;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanPresentScheduler;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanPresentFlightRecorder;
import top.ceroxe.mcvulkanrt.renderer.presentation.wsi.VulkanSurfaceFrameTransaction;
import top.ceroxe.mcvulkanrt.renderer.rt.device.VulkanQueueHostSync;
import top.ceroxe.mcvulkanrt.mixin.accessor.VulkanGpuSurfaceAccessor;

import java.nio.IntBuffer;

/**
 * Captures the real Vulkan viewport queue depth after the driver has created
 * the swapchain.  The requested count is not proof of the actual count: the
 * driver is permitted to return more images, and UE's viewport explicitly
 * consumes that returned count when sizing its frame resources.
 */
@Mixin(value = VulkanGpuSurface.class, remap = false)
public abstract class VulkanGpuSurfaceMixin {
    private static final int VK_NOT_READY = 1;

    @Redirect(
            method = "present()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkQueuePresentKHR(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkPresentInfoKHR;)I"
            ),
            remap = false
    )
    private int mcvulkanrt$externallySynchronizeQueuePresent(VkQueue queue, VkPresentInfoKHR presentInfo) {
        return VulkanQueueHostSync.present(queue, presentInfo);
    }

    @Shadow @Final private LongList swapchainImages;
    @Shadow @Final private VulkanDevice device;
    @Shadow @Final private long surface;

    /**
     * Expands only the creation-time queue request. The original surface still
     * receives and owns the driver-returned images and creates exactly one
     * present semaphore for each of them.
     */
    @ModifyArg(
            method = "configure(Lcom/mojang/blaze3d/systems/GpuSurface$Configuration;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkCreateSwapchainKHR(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"
            ),
            index = 1,
            remap = false
    )
    private VkSwapchainCreateInfoKHR mcvulkanrt$selectCapabilityClampedImageDepth(
            VkSwapchainCreateInfoKHR createInfo
    ) throws SurfaceException {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.calloc(stack);
            VulkanGpuSurface.throwIfFailure(
                    KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR(
                            device.vkDevice().getPhysicalDevice(),
                            surface,
                            capabilities
                    ),
                    "Failed to re-read surface capabilities before RT swapchain creation"
            );
            MinecraftFramePacingPolicy.VulkanSwapchainImageRequest request =
                    MinecraftFramePacingPolicy.selectVulkanSwapchainImageRequest(
                            capabilities.minImageCount(),
                            capabilities.maxImageCount()
                    );
            createInfo.minImageCount(request.selectedMinimumImages());
            MinecraftFramePacingPolicy.observeVulkanSwapchainImageRequest(request);
        }
        return createInfo;
    }

    @Inject(method = "configure(Lcom/mojang/blaze3d/systems/GpuSurface$Configuration;)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$drainAsyncPresentBeforeSwapchainReconfigure(
            GpuSurface.Configuration configuration,
            CallbackInfo callbackInfo
    ) {
        VulkanPresentScheduler.drainBeforeSurfaceReconfigure((VulkanGpuSurface) (Object) this, "swapchainReconfigure");
    }

    @Inject(method = "close()V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$closeAsyncPresentBeforeSurfaceClose(CallbackInfo callbackInfo) {
        VulkanPresentScheduler.close((VulkanGpuSurface) (Object) this);
    }

    @Inject(
            method = "configure(Lcom/mojang/blaze3d/systems/GpuSurface$Configuration;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$observeCreatedSwapchain(
            GpuSurface.Configuration configuration,
            CallbackInfo callbackInfo
    ) {
        VulkanPresentScheduler.resetAfterSurfaceReconfigure((VulkanGpuSurface) (Object) this);
        MinecraftFramePacingPolicy.observeVulkanSwapchainConfiguration(
                configuration.presentMode(),
                swapchainImages.size()
        );
    }

    /**
     * Makes only the explicitly deferred RT acquire non-blocking.
     *
     * <p>Returning {@code VK_NOT_READY} to Mojang's implementation would be
     * invalid: it would store image index {@code -1} and the outer
     * {@code GpuSurface} would then claim ownership of a non-existent image.
     * Throwing before that code continues leaves its state untouched; the
     * outer frame transaction recognises the marker and deliberately retains
     * the last presented frame.</p>
     */
    @Redirect(
            method = "acquireNextTexture()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/KHRSwapchain;vkAcquireNextImageKHR(Lorg/lwjgl/vulkan/VkDevice;JJJJLjava/nio/IntBuffer;)I"
            ),
            remap = false
    )
    private int mcvulkanrt$probeLateSwapchainImageWithoutBlocking(
            VkDevice vkDevice,
            long swapchain,
            long timeoutNanos,
            long semaphore,
            long fence,
            IntBuffer imageIndex
    ) throws SurfaceException {
        long startedNanos = System.nanoTime();
        boolean late = VulkanSurfaceFrameTransaction.usesNonBlockingLateAcquire();
        int result = KHRSwapchain.vkAcquireNextImageKHR(
                vkDevice, swapchain, late ? 0L : timeoutNanos, semaphore, fence, imageIndex
        );
        VulkanPresentFlightRecorder.recordAcquire(
                result,
                imageIndex.get(0),
                semaphore,
                swapchain,
                late ? 0L : timeoutNanos,
                System.nanoTime() - startedNanos,
                late
        );
        if (result == org.lwjgl.vulkan.VK10.VK_SUCCESS || result == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
            VulkanPresentScheduler.onImageAcquired((VulkanGpuSurface) (Object) this, imageIndex.get(0));
        }
        if (result == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
            VulkanPresentFlightRecorder.dumpOnFailure("vkAcquireNextImageKHR returned VK_TIMEOUT");
        }
        if (!late) {
            return result;
        }
        VulkanSurfaceFrameTransaction.recordNonBlockingLateAcquireResult(
                result,
                System.nanoTime() - startedNanos,
                VK_NOT_READY
        );
        if (result == VK_NOT_READY) {
            throw new SurfaceException("MCVulkanRT deferred Vulkan acquire: VK_NOT_READY");
        }
        return result;
    }

    @Inject(method = "blitFromTexture(Lcom/mojang/blaze3d/systems/CommandEncoderBackend;Lcom/mojang/blaze3d/textures/GpuTextureView;)V", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$recordBlitSignal(
            com.mojang.blaze3d.systems.CommandEncoderBackend encoder,
            com.mojang.blaze3d.textures.GpuTextureView textureView,
            CallbackInfo callbackInfo
    ) {
        VulkanGpuSurfaceAccessor access = (VulkanGpuSurfaceAccessor) (Object) this;
        int imageIndex = access.mcvulkanrt$currentImageIndex();
        long[] semaphores = access.mcvulkanrt$presentSemaphores();
        long semaphore = imageIndex >= 0 && imageIndex < semaphores.length ? semaphores[imageIndex] : 0L;
        VulkanPresentFlightRecorder.recordBlitSignal(imageIndex, semaphore, access.mcvulkanrt$swapchain());
    }

}
