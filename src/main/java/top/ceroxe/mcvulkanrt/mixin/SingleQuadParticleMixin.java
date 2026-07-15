package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.VanillaParticleRenderStateAdapter;

@Mixin(value = SingleQuadParticle.class, remap = false)
public abstract class SingleQuadParticleMixin {
    @Shadow protected TextureAtlasSprite sprite;
    @Shadow protected float alpha;

    @Inject(
            method = "extractRotatedQuad(Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;Lorg/joml/Quaternionf;FFFF)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beginParticleMetadata(
            QuadParticleRenderState state,
            Quaternionf rotation,
            float x,
            float y,
            float z,
            float partialTick,
            CallbackInfo callbackInfo
    ) {
        ParticleAccessor particle = (ParticleAccessor) (Object) this;
        int lifetime = particle.mcvulkanrt$lifetime();
        float ageFraction = lifetime <= 0
                ? 1.0F
                : Math.min(1.0F, (particle.mcvulkanrt$age() + partialTick) / lifetime);
        VanillaParticleRenderStateAdapter.beginParticle(sprite, ageFraction, alpha);
    }

    @Inject(
            method = "extractRotatedQuad(Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;Lorg/joml/Quaternionf;FFFF)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$endParticleMetadata(
            QuadParticleRenderState state,
            Quaternionf rotation,
            float x,
            float y,
            float z,
            float partialTick,
            CallbackInfo callbackInfo
    ) {
        VanillaParticleRenderStateAdapter.endParticle();
    }
}
