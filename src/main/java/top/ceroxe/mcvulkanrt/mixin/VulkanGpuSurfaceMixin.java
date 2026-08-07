package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vulkan.VulkanGpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.presentation.RtPresentationRuntime;

/** Observes the final surface outcome; RT world composition happens earlier in mainRenderTarget. */
@Mixin(VulkanGpuSurface.class)
abstract class VulkanGpuSurfaceMixin {
    @Shadow private boolean swapchainOutOfDate;

    @Inject(method = "present", at = @At("RETURN"))
    private void mcvulkanrt$afterSurfacePresent(CallbackInfo callback) {
        RtPresentationRuntime.surfacePresented(!swapchainOutOfDate);
    }
}
