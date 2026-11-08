package top.ceroxe.mcvulkanrt.mixin;

import java.util.Queue;
import net.minecraft.client.particle.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ParticleGroup.class)
public interface ParticleGroupAccess {
    @Accessor("particles") Queue<? extends Particle> mcvulkanrt$particles();
}
