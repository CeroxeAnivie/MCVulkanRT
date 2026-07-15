package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = Particle.class, remap = false)
public interface ParticleAccessor {
    @Accessor("age")
    int mcvulkanrt$age();

    @Accessor("lifetime")
    int mcvulkanrt$lifetime();
}
