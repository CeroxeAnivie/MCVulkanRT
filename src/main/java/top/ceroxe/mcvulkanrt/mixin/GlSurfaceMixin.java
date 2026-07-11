package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.opengl.GlSurface;
import com.mojang.blaze3d.systems.GpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.renderer.MinecraftFramePacingPolicy;

@Mixin(value = GlSurface.class, remap = false)
public abstract class GlSurfaceMixin {
    @Shadow
    private long windowHandle;

    @Inject(method = "present()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void mcvulkanrt$bypassBlockingNativeSurfacePresent(CallbackInfo callbackInfo) {
        if (MinecraftFramePacingPolicy.shouldBypassNativeSurfacePresent()) {
            callbackInfo.cancel();
        }
    }

    @Inject(
            method = "configure(Lcom/mojang/blaze3d/systems/GpuSurface$Configuration;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$forceSwapIntervalZeroAfterConfigure(
            GpuSurface.Configuration configuration,
            CallbackInfo callbackInfo
    ) {
        MinecraftFramePacingPolicy.enforceSwapIntervalZeroAfterSurfaceConfiguration(
                windowHandle,
                configuration == null ? null : configuration.presentMode(),
                configuration == null ? "glSurfaceConfigure" : "glSurfaceConfigure:" + configuration.presentMode()
        );
    }
}
