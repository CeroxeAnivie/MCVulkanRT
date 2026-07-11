package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.systems.GpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;

import java.util.Collection;

@Mixin(value = GpuSurface.PresentMode.class, remap = false)
public abstract class GpuSurfacePresentModeMixin {
    @Inject(
            method = "getSupportedVsyncMode(Ljava/util/Collection;Z)Lcom/mojang/blaze3d/systems/GpuSurface$PresentMode;",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private static void mcvulkanrt$forceImmediatePresentForRtReplacement(
            Collection<GpuSurface.PresentMode> supportedModes,
            boolean vsync,
            CallbackInfoReturnable<GpuSurface.PresentMode> callbackInfo
    ) {
        GpuSurface.PresentMode forcedMode = MinecraftFramePacingPolicy.immediatePresentMode(supportedModes);
        if (forcedMode != null) {
            callbackInfo.setReturnValue(forcedMode);
        }
    }
}
