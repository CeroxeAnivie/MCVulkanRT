package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.lighting.*;

@Mixin(SingleQuadParticle.class)
abstract class ParticleColorMixin implements ParticleColorAccess {
    @Shadow protected float rCol, gCol, bCol, alpha;
    @Shadow protected TextureAtlasSprite sprite;
    @Shadow public abstract float getQuadSize(float partialTick);
    @Override public int mcvulkanrt$emissionColor() {
        return EmissionColors.tint(EmissionColors.sprite(sprite), rCol, gCol, bCol);
    }
    @Override public float mcvulkanrt$emissionHalfSize(float partialTick) { return getQuadSize(partialTick); }
    @Override public float mcvulkanrt$emissionAlpha() { return alpha; }
}
