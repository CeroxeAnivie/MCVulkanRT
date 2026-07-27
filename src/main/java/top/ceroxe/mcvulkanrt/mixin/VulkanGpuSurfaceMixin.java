package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.systems.CommandEncoderBackend;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuSurface;
import it.unimi.dsi.fastutil.longs.LongList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;

/** Thin surface hook; all Vulkan ownership and failure policy remains in the G10 presenter. */
@Mixin(VulkanGpuSurface.class)
abstract class VulkanGpuSurfaceMixin {
    @Shadow @Final private VulkanDevice device;
    @Shadow @Final private LongList swapchainImages;
    @Shadow @Final private long[] acquireSemaphores;
    @Shadow private int currentAcquireSemaphore;
    @Shadow private long[] presentSemaphores;
    @Shadow private int currentImageIndex;
    @Shadow @Final private int swapchainImageFormat;
    @Shadow private int swapchainWidth;
    @Shadow private int swapchainHeight;
    @Shadow private boolean swapchainOutOfDate;

    @Unique private boolean mcvulkanrt$rtBlitScheduled;

    @Inject(method = "blitFromTexture", at = @At("HEAD"), cancellable = true)
    private void mcvulkanrt$replaceSurfaceBlit(
            CommandEncoderBackend commandEncoder,
            GpuTextureView vanillaTexture,
            CallbackInfo callback
    ) {
        if (mcvulkanrt$rtBlitScheduled) {
            RtPresentationRuntime.surfacePresented(false);
            mcvulkanrt$rtBlitScheduled = false;
        }
        if (swapchainOutOfDate || currentImageIndex < 0
                || currentImageIndex >= presentSemaphores.length) return;
        boolean replaced = RtPresentationRuntime.blit(
                device,
                swapchainImages.getLong(currentImageIndex),
                swapchainImageFormat,
                swapchainWidth,
                swapchainHeight,
                acquireSemaphores[currentAcquireSemaphore],
                presentSemaphores[currentImageIndex]
        );
        if (!replaced) return;
        mcvulkanrt$rtBlitScheduled = true;
        callback.cancel();
    }

    @Inject(method = "present", at = @At("RETURN"))
    private void mcvulkanrt$afterSurfacePresent(CallbackInfo callback) {
        if (!mcvulkanrt$rtBlitScheduled) return;
        mcvulkanrt$rtBlitScheduled = false;
        RtPresentationRuntime.surfacePresented(!swapchainOutOfDate);
    }
}
