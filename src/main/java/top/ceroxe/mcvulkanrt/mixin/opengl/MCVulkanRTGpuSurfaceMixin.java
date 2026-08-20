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
    @Inject(method = "present", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$recordPresentedFrame(CallbackInfo callbackInfo) {
        RendererApiRuntime.current().hostFramePresented();
    }
}
