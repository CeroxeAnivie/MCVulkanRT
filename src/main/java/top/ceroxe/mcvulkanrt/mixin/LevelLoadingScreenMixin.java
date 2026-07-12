package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.gui.screens.LevelLoadingScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

/**
 * Observes, but never controls, the exact vanilla loading-screen release edge.
 *
 * <p>LevelLoadingScreen closes itself after LevelLoadTracker sees the vanilla
 * player-section callback. RT must be ready before this TAIL hook runs; changing
 * that callback or cancelling onClose would hide a renderer stall behind UI.</p>
 */
@Mixin(value = LevelLoadingScreen.class, remap = false)
public abstract class LevelLoadingScreenMixin {
    @Inject(
            method = "tick()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/screens/LevelLoadingScreen;onClose()V"
            ),
            remap = false
    )
    private void mcvulkanrt$observeVanillaLoadingReady(CallbackInfo callbackInfo) {
        RenderObservationHooks.levelLoadingScreenReady();
    }

    @Inject(method = "onClose()V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$observeVanillaLoadingCloseHead(CallbackInfo callbackInfo) {
        RenderObservationHooks.takeoverLifecycleEdge("loadingCloseHead");
    }

    @Inject(method = "onClose()V", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$observeVanillaLoadingHidden(CallbackInfo callbackInfo) {
        RenderObservationHooks.takeoverLifecycleEdge("loadingCloseTail");
        RenderObservationHooks.levelLoadingScreenHidden();
    }
}
