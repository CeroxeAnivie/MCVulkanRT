package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.transientstate.MinecraftTransientRenderStateAdapter;

/** Counts actual extracted quad primitives rather than particle groups or render passes. */
@Mixin(QuadParticleRenderState.class)
abstract class QuadParticleRenderStateMixin {
    @Inject(method = "add", at = @At("RETURN"))
    private void mcvulkanrt$afterParticleExtracted(
            SingleQuadParticle.Layer layer,
            float x, float y, float z,
            float xRot, float yRot, float zRot, float wRot,
            float scale, float u0, float u1, float v0, float v1,
            int color, int lightCoords,
            CallbackInfo callback
    ) {
        MinecraftTransientRenderStateAdapter.recordParticle(
                layer.translucent(), layer.textureAtlasLocation().hashCode(),
                x, y, z, xRot, yRot, zRot, wRot,
                scale, u0, u1, v0, v1, color, lightCoords
        );
    }
}
