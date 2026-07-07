package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeAutoWorldLoader;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeCameraPoseController;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeScreenshotCapture;

@Mixin(value = Minecraft.class, remap = false)
public abstract class MinecraftMixin {
    @Inject(method = "renderFrame(Z)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$beforeRenderFrame(boolean tick, CallbackInfo callbackInfo) {
        Minecraft minecraft = (Minecraft) (Object) this;
        SmokeCameraPoseController.beforeRenderFrame(minecraft);
        RenderObservationHooks.frameThrottleState(minecraft);
        RenderObservationHooks.frameStart(tick);
    }

    @Inject(method = "renderFrame(Z)V", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$afterRenderFrame(boolean tick, CallbackInfo callbackInfo) {
        RenderObservationHooks.frameEnd();
        SmokeAutoWorldLoader.afterRenderFrame((Minecraft) (Object) this);
        SmokeScreenshotCapture.afterRenderFrame((Minecraft) (Object) this);
    }
}
