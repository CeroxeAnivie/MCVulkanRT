package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceCatalog;

/** Advances the detached RT timeline exactly once after vanilla advances all tickable textures. */
@Mixin(TextureManager.class)
public abstract class TextureManagerMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void mcvulkanrt$afterTextureTick(CallbackInfo callback) {
        RtAssetResourceCatalog.tickAnimations();
    }
}
