package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.SpriteLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.capture.RtVanillaBlockAtlasCapture;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneRuntime;

/** Captures the resolved block atlas only for explicit G1 replay diagnostics. */
@Mixin(TextureAtlas.class)
abstract class CaptureFirstTextureAtlasMixin {
    @Inject(method = "upload", at = @At("RETURN"))
    private void mcvulkanrt$dumpBlockAtlas(SpriteLoader.Preparations preparations, CallbackInfo callback) {
        TextureAtlas atlas = (TextureAtlas) (Object) this;
        if (TextureAtlas.LOCATION_BLOCKS.equals(atlas.location())) {
            RtDynamicSceneRuntime.onBlockAtlasUploaded();
        }
        if (RtVanillaBlockAtlasCapture.enabled()) {
            RtVanillaBlockAtlasCapture.dumpIfConfigured(atlas);
        }
    }
}
