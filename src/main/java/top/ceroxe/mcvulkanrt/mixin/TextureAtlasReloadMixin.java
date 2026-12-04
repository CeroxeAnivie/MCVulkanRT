package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.BlockAtlas;
import top.ceroxe.mcvulkanrt.bridge.TerrainBridge;
import top.ceroxe.mcvulkanrt.bridge.VisibleBlockAnimations;

/** Do not pair newly packed sprites with compiled geometry from the previous atlas. */
@Mixin(TextureAtlas.class)
abstract class TextureAtlasReloadMixin {
    @Inject(method = "upload", at = @At("HEAD"))
    private void invalidateOldAtlas(CallbackInfo ci) {
        var atlas = (TextureAtlas)(Object)this;
        if (!BlockAtlas.TEXTURE_LOCATION.equals(atlas.location())) return;
        VisibleBlockAnimations.atlas(null);
        BlockAtlas.beginUpload();
        TerrainBridge.beginResourceReload();
    }

    // Fabric installs the new finder at RETURN with the default injection order (1000).
    @Inject(method = "upload", at = @At("RETURN"), order = 1100)
    private void publishBlockSpriteFinder(CallbackInfo ci) {
        var atlas = (TextureAtlas)(Object)this;
        if (BlockAtlas.TEXTURE_LOCATION.equals(atlas.location())) {
            BlockAtlas.finishUpload(atlas);
            top.ceroxe.mcvulkanrt.bridge.PipelineSurface.reload();
            VisibleBlockAnimations.atlas(atlas);
        }
    }
}
