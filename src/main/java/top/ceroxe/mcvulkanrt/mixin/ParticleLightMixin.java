package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.FireworkParticles;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.lighting.*;

@Mixin(Particle.class)
abstract class ParticleLightMixin implements ParticleEmitter {
    @Unique private BlockParticleSource mcvulkanrt$source;
    @Override public void mcvulkanrt$blockSource(BlockParticleSource source) { mcvulkanrt$source = source; }
    @Shadow protected double x, y, z, xo, yo, zo;
    @Shadow protected int age, lifetime;
    @Shadow protected float bbWidth;
    @Shadow protected abstract int getLightCoords(float partialTick);
    @Shadow public abstract boolean isAlive();
    @Inject(method="getLightCoords", at=@At("HEAD"), cancellable=true)
    private void noInheritedLight(float partialTick, CallbackInfoReturnable<Integer> result) {
        if (IntrinsicLightProbe.active()) result.setReturnValue(0);
    }
    @Override public void mcvulkanrt$capture(DynamicLightBuffer target, float partialTick, BlockLightIndex.SectionRange range) {
        if (!isAlive()) return;
        if (mcvulkanrt$source != null && mcvulkanrt$source.represented(range)) {
            BlockParticleSource.suppressedParticle();
            return;
        }
        ParticleColorAccess colored=(Object)this instanceof ParticleColorAccess quad ? quad : null;
        // The firework flash is a four-tick explosion. Its billboard inherits the scene lightmap;
        // its emission must not vanish in a dark room or depend on its billboard being extracted.
        float power;
        if((Object)this instanceof FireworkParticles.OverlayParticle)power=ParticleEmission.burstPower(age,lifetime,partialTick,colored==null?1:colored.mcvulkanrt$emissionAlpha());
        else {
            int light=getLightCoords(partialTick);
            if(ParticleEmission.blockLevel(light)==0)return;
            float halfSize=colored==null?bbWidth*.5f:colored.mcvulkanrt$emissionHalfSize(partialTick);
            float alpha=colored==null?1:colored.mcvulkanrt$emissionAlpha();
            power=ParticleEmission.power(light,halfSize,alpha,age,lifetime,partialTick);
        }
        if(power<=0) return;
        int color=colored==null?0xffffff:colored.mcvulkanrt$emissionColor();
        target.addObserved(this, xo+(x-xo)*partialTick, yo+(y-yo)*partialTick, zo+(z-zo)*partialTick, 15, color, .03f,power);
    }
}
