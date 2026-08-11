package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.SpriteLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.capture.RtVanillaBlockAtlasCapture;
import top.ceroxe.mcvulkanrt.integration.capture.RtVanillaBlockAtlasPayloadCapture;
import top.ceroxe.mcvulkanrt.integration.capture.RtVanillaAtlasPayloadCapture;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneRuntime;

/** Captures the resolved block atlas only for explicit G1 replay diagnostics. */
@Mixin(TextureAtlas.class)
abstract class CaptureFirstTextureAtlasMixin {
    @Unique
    private RtVanillaBlockAtlasPayloadCapture.Prepared mcvulkanrt$pendingPayload;

    @Unique
    private RtVanillaAtlasPayloadCapture.Prepared mcvulkanrt$pendingPreparedGeometryPayload;

    @Inject(method = "upload", at = @At("HEAD"))
    private void mcvulkanrt$prepareBlockAtlas(SpriteLoader.Preparations preparations, CallbackInfo callback) {
        TextureAtlas atlas = (TextureAtlas) (Object) this;
        if (RtVanillaAtlasPayloadCapture.enabled()) {
            try {
                mcvulkanrt$pendingPreparedGeometryPayload =
                        RtVanillaAtlasPayloadCapture.prepare(atlas.location(), preparations);
            } catch (RuntimeException failure) {
                mcvulkanrt$pendingPreparedGeometryPayload = null;
                RtVanillaAtlasPayloadCapture.reject(atlas.location(), failure);
            }
        }
        if (!TextureAtlas.LOCATION_BLOCKS.equals(((TextureAtlas) (Object) this).location())
                || !RtVanillaBlockAtlasPayloadCapture.enabled()) {
            return;
        }
        try {
            mcvulkanrt$pendingPayload = RtVanillaBlockAtlasPayloadCapture.prepare(preparations);
        } catch (RuntimeException failure) {
            mcvulkanrt$pendingPayload = null;
            RtVanillaBlockAtlasPayloadCapture.reject(failure);
        }
    }

    @Inject(method = "upload", at = @At("RETURN"))
    private void mcvulkanrt$dumpBlockAtlas(SpriteLoader.Preparations preparations, CallbackInfo callback) {
        TextureAtlas atlas = (TextureAtlas) (Object) this;
        if (mcvulkanrt$pendingPreparedGeometryPayload != null) {
            RtVanillaAtlasPayloadCapture.commit(mcvulkanrt$pendingPreparedGeometryPayload);
            mcvulkanrt$pendingPreparedGeometryPayload = null;
        }
        if (TextureAtlas.LOCATION_BLOCKS.equals(atlas.location())) {
            long revision = RtDynamicSceneRuntime.onBlockAtlasUploaded(
                    mcvulkanrt$pendingPayload == null ? 0L
                            : mcvulkanrt$pendingPayload.fingerprint());
            if (mcvulkanrt$pendingPayload != null && revision > 0L) {
                RtVanillaBlockAtlasPayloadCapture.commit(mcvulkanrt$pendingPayload, revision);
            }
            mcvulkanrt$pendingPayload = null;
        }
        if (RtVanillaBlockAtlasCapture.enabled()) {
            RtVanillaBlockAtlasCapture.dumpIfConfigured(atlas);
        }
    }
}
