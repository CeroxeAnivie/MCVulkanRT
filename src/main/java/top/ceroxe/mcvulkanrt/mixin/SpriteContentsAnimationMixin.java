package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.integration.asset.RtSpriteAnimationMetadataCarrier;

/**
 * Captures the exact private animation object at its owning method boundary.
 *
 * <p>The vanilla field type is the private nested {@code SpriteContents.AnimatedTexture}; an
 * accessor that pretends its descriptor is {@code Object} cannot be remapped safely. Capturing the
 * return value here keeps the mapping exact without reflection, while the added {@code Object}
 * field provides a stable project-owned bridge to the reload-thread freezer.</p>
 */
@Mixin(SpriteContents.class)
abstract class SpriteContentsAnimationMixin implements RtSpriteAnimationMetadataCarrier {
    @Unique private Object mcvulkanrt$animationMetadata;

    @Inject(method = "createAnimatedTexture", at = @At("RETURN"))
    private void mcvulkanrt$captureAnimationMetadata(
            FrameSize frameSize,
            int fullWidth,
            int fullHeight,
            AnimationMetadataSection metadata,
            CallbackInfoReturnable<?> callback
    ) {
        mcvulkanrt$animationMetadata = callback.getReturnValue();
    }

    @Override
    public Object mcvulkanrt$animationMetadata() {
        return mcvulkanrt$animationMetadata;
    }
}
