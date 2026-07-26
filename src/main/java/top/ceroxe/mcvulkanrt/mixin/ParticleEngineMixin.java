package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** Observes a successful particle factory result without claiming later queue/pool admission. */
@Mixin(ParticleEngine.class)
abstract class ParticleEngineMixin {
    @Inject(method = "createParticle", at = @At("RETURN"))
    private void mcvulkanrt$afterParticleCreated(
            ParticleOptions options,
            double x,
            double y,
            double z,
            double velocityX,
            double velocityY,
            double velocityZ,
            CallbackInfoReturnable<Particle> callback
    ) {
        if (callback.getReturnValue() == null) return;
        McAuthorityObservers.emit(
                McAuthorityEventType.PARTICLE_FACTORY_CREATED,
                0,
                BuiltInRegistries.PARTICLE_TYPE.getId(options.getType()),
                0L,
                Double.doubleToRawLongBits(x),
                Double.doubleToRawLongBits(y),
                Double.doubleToRawLongBits(z),
                Double.doubleToRawLongBits(velocityX),
                Double.doubleToRawLongBits(velocityY),
                Double.doubleToRawLongBits(velocityZ)
        );
    }
}
