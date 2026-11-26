package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.ScreenEffectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;

@Mixin(ScreenEffectRenderer.class)
abstract class LiquidOverlayMixin {
    // The medium already supplies absorption/scattering. A second camera-fixed water
    // texture paints spurious waves over solid walls and the player's entire view.
    @Inject(method="submitWater",at=@At("HEAD"),cancellable=true)
    private static void physicalWaterView(CallbackInfo ci){
        if(LiquidMedia.enabled()&&!Boolean.getBoolean("mcvulkanrt.keepVanillaWaterOverlay"))ci.cancel();
    }
}
