package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureAtlas.class)
abstract class WaterSweepAtlasMixin {
    // Atlas upload already drew frame zero. In a static A/B, independent client ticks
    // would move cutout silhouettes even when the server and camera clocks are locked.
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void holdStaticSweepAtlas(CallbackInfo ci) {
        if (Boolean.getBoolean("mcvulkanrt.waterSweepStaticOccluders")) ci.cancel();
    }
}
