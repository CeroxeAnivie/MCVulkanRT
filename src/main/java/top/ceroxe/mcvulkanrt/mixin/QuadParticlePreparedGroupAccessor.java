package top.ceroxe.mcvulkanrt.mixin;

import java.util.Map;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer$PreparedGroup")
public interface QuadParticlePreparedGroupAccessor {
    @Accessor("layers")
    Map<SingleQuadParticle.Layer, StagedVertexBuffer.Draw> mcvulkanrt$layers();
}
