package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.systems.GpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.renderer.G3PackageRuntime;

/** Promotes only a completed G3 CPU frame at Minecraft's real surface-present boundary. */
@Mixin(GpuSurface.class)
public abstract class MCVulkanRTGpuSurfaceMixin {
    @Inject(method = "present", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$present(CallbackInfo callbackInfo) {
        G3PackageRuntime.current().hostPresent();
    }
}
