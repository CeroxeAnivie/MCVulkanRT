package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.systems.GpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.renderer.RendererApiRuntime;

/**
 * Marks the only host boundary that can promote an accepted world image to visible evidence.
 * The RT runtime never treats command completion or a queued copy as a presented frame.
 */
@Mixin(GpuSurface.class)
public abstract class MCVulkanRTGpuSurfaceMixin {
    @Inject(method = "close", at = @At("HEAD"), cancellable = true, remap = false)
    private void mcvulkanrt$avoidCloseWhileImageIsAcquired(CallbackInfo callbackInfo) {
        // Minecraft can begin shutdown between acquireNextTexture and the render-thread
        // present callback.  GpuSurface.close() throws in that state, aborting the rest of
        // Minecraft.close() and preventing the device/semantic command-source footers from
        // being flushed.  The process is already tearing down, so leave this surface backend
        // to the owning device/process teardown instead of manufacturing a shutdown crash.
        if (((GpuSurface) (Object) this).isAcquired()) callbackInfo.cancel();
    }

    @Inject(method = "present", at = @At(value = "HEAD"), cancellable = true, remap = false)
    private void mcvulkanrt$prepareHostPresent(CallbackInfo callbackInfo) {
        if (RendererApiRuntime.current().shouldBlockHostPresent()) callbackInfo.cancel();
    }

    @Inject(method = "present", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$recordPresentedFrame(CallbackInfo callbackInfo) {
        RendererApiRuntime.current().hostFramePresented();
    }
}
