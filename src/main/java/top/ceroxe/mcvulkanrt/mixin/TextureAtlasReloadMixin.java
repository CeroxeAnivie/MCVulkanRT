package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;

/** Do not pair newly packed sprites with compiled geometry from the previous atlas. */
@Mixin(TextureAtlas.class)
abstract class TextureAtlasReloadMixin {
    @Inject(method = "upload", at = @At("HEAD"))
    private void invalidateOldAtlas(CallbackInfo ci) {
        var atlas = (TextureAtlas)(Object)this;
        if (TextureAtlas.LOCATION_BLOCKS.equals(atlas.location())) TerrainBridge.beginResourceReload();
    }
}
