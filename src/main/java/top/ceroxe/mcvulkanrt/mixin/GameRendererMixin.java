package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

@Mixin(value = GameRenderer.class, remap = false)
public abstract class GameRendererMixin {
    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$beforeRenderLevel(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        RenderObservationHooks.gameLevelRenderStart();
    }

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$afterRenderLevel(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        RenderObservationHooks.gameLevelRenderEnd();
    }
}
