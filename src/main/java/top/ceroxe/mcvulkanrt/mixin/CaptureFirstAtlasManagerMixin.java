package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.capture.RtCaptureFirstExternalTextureResources;
import top.ceroxe.mcvulkanrt.integration.capture.RtCaptureFirstResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.capture.RtVanillaAtlasPayloadCapture;

/** Publishes all vanilla atlases as one capture-first resource generation. */
@Mixin(AtlasManager.class)
abstract class CaptureFirstAtlasManagerMixin {
    @Unique
    private static final Logger MCVULKANRT$LOGGER =
            LoggerFactory.getLogger("MCVulkanRT/CaptureFirst");

    /** Invalidates the old closure before the first atlas of a reload is uploaded. */
    @Inject(method = "updateSpriteMaps", at = @At("HEAD"))
    private void mcvulkanrt$beginAtlasPublication(
            AtlasManager.PendingStitchResults pending,
            CallbackInfo callback
    ) {
        RtCaptureFirstResourceGeneration.invalidate();
        RtCaptureFirstExternalTextureResources.invalidate();
        RtVanillaAtlasPayloadCapture.reset();
    }

    /** Makes the complete atlas set and standalone resource view visible atomically by generation. */
    @Inject(method = "updateSpriteMaps", at = @At("RETURN"))
    private void mcvulkanrt$completeAtlasPublication(
            AtlasManager.PendingStitchResults pending,
            CallbackInfo callback
    ) {
        long generation = RtCaptureFirstResourceGeneration.publishAfterBlockAtlasUpload();
        try {
            RtCaptureFirstExternalTextureResources.publish(
                    generation, Minecraft.getInstance().getResourceManager()
            );
        } catch (RuntimeException failure) {
            // Never leave a generation visible without its matching standalone texture source.
            RtCaptureFirstResourceGeneration.invalidate();
            RtCaptureFirstExternalTextureResources.invalidate();
            throw failure;
        }
        MCVULKANRT$LOGGER.info(
                "MCVulkanRT capture-first resource generation published: generation={} atlas=all",
                generation
        );
    }
}
