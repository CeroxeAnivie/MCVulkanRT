package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.renderer.LightmapRenderStateExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hold the vanilla lightmap's block flicker at its neutral value across fixture captures. */
@Mixin(LightmapRenderStateExtractor.class)
abstract class BrightnessLightmapMixin {
    @Shadow private float blockLightFlicker;

    @Inject(method = "tick", at = @At("RETURN"))
    private void mcvulkanrt$stabilizeBrightnessFixture(CallbackInfo callback) {
        if (Boolean.getBoolean("mcvulkanrt.lightBrightnessTest") || Boolean.getBoolean("mcvulkanrt.receiverFixture")) blockLightFlicker = 0;
    }
}
