package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.integration.actor.MinecraftActorSpriteCapture;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;
import top.ceroxe.mcvulkanrt.integration.transientstate.MinecraftTransientRenderStateAdapter;

/** Captures the exact final quad plus its reversible, resource-generation-scoped sprite ID. */
@Mixin(SingleQuadParticle.class)
abstract class QuadParticleRenderStateMixin {
    @Shadow
    protected TextureAtlasSprite sprite;

    @Redirect(
            method = "extractRotatedQuad("
                    + "Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;"
                    + "Lorg/joml/Quaternionf;FFFF)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;"
                            + "add(Lnet/minecraft/client/particle/SingleQuadParticle$Layer;"
                            + "FFFFFFFFFFFFII)V"
            )
    )
    private void mcvulkanrt$captureParticleWithSprite(
            QuadParticleRenderState renderState,
            SingleQuadParticle.Layer layer,
            float x, float y, float z,
            float xRot, float yRot, float zRot, float wRot,
            float scale, float u0, float u1, float v0, float v1,
            int color, int lightCoords
    ) {
        // Preserve vanilla extraction before observing it. If the RT observer fails, vanilla's
        // state remains complete and the fail-closed gate records the observer failure.
        renderState.add(
                layer, x, y, z, xRot, yRot, zRot, wRot,
                scale, u0, u1, v0, v1, color, lightCoords
        );
        try {
            MinecraftTransientRenderStateAdapter.recordParticle(
                    layer.translucent(), MinecraftActorSpriteCapture.freeze(sprite),
                    x, y, z, xRot, yRot, zRot, wRot, scale,
                    MinecraftTransientRenderStateAdapter.localCoordinate(
                            u0, sprite.getU0(), sprite.getU1()),
                    MinecraftTransientRenderStateAdapter.localCoordinate(
                            u1, sprite.getU0(), sprite.getU1()),
                    MinecraftTransientRenderStateAdapter.localCoordinate(
                            v0, sprite.getV0(), sprite.getV1()),
                    MinecraftTransientRenderStateAdapter.localCoordinate(
                            v1, sprite.getV0(), sprite.getV1()),
                    color, lightCoords
            );
        } catch (RuntimeException invalidCapture) {
            // Vanilla already owns a complete render-state entry. Fail only the RT gate so an
            // observer defect cannot crash or truncate the authoritative renderer path.
            McAuthorityObservers.markTransientStateFailure();
        }
    }
}
