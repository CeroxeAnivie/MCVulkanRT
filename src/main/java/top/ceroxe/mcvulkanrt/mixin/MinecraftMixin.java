package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

@Mixin(value = Minecraft.class, remap = false)
public abstract class MinecraftMixin {
    @Inject(method = "renderFrame(Z)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$beforeRenderFrame(boolean tick, CallbackInfo callbackInfo) {
        RenderObservationHooks.frameStart(tick);
    }

    @Inject(method = "renderFrame(Z)V", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$afterRenderFrame(boolean tick, CallbackInfo callbackInfo) {
        RenderObservationHooks.frameEnd();
    }
}
