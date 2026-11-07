package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.lighting.*;

@Mixin(Particle.class)
abstract class ParticleLightMixin implements ParticleEmitter {
    @Shadow protected double x, y, z, xo, yo, zo;
    @Shadow protected abstract int getLightCoords(float partialTick);
    @Shadow public abstract boolean isAlive();
    @Inject(method="getLightCoords", at=@At("HEAD"), cancellable=true)
    private void noInheritedLight(float partialTick, CallbackInfoReturnable<Integer> result) {
        if (IntrinsicLightProbe.active()) result.setReturnValue(0);
    }
    @Override public void mcvulkanrt$capture(DynamicLightBuffer target, float partialTick) {
        if (!isAlive()) return;
        float level = ParticleEmission.blockLevel(getLightCoords(partialTick));
        if (level <= 0) return;
        int color = 0xffffff;
        if ((Object)this instanceof ParticleColorAccess colored) color = colored.mcvulkanrt$emissionColor();
        target.addObserved(this, xo+(x-xo)*partialTick, yo+(y-yo)*partialTick, zo+(z-zo)*partialTick, level, color, .03f);
    }
}
