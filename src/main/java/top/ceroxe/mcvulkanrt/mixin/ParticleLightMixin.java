package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.Particle;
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
        int color = 0xffffff;
        float halfSize=bbWidth*.5f,alpha=1;
        if ((Object)this instanceof ParticleColorAccess colored) {
            color = colored.mcvulkanrt$emissionColor();
            halfSize=colored.mcvulkanrt$emissionHalfSize(partialTick); alpha=colored.mcvulkanrt$emissionAlpha();
        }
        float power=ParticleEmission.power(getLightCoords(partialTick),halfSize,alpha,age,lifetime,partialTick);
        if(power<=0) return;
        target.addObserved(this, xo+(x-xo)*partialTick, yo+(y-yo)*partialTick, zo+(z-zo)*partialTick, 15, color, .03f,power);
    }
}
