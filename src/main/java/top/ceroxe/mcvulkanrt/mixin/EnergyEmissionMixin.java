package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.entity.layers.EnergySwirlLayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.lighting.EmissionColors;
import top.ceroxe.mcvulkanrt.lighting.EmissionLayer;

/** Observe the same powered predicate and authored texture used by the native layer. */
@Mixin(EnergySwirlLayer.class)
abstract class EnergyEmissionMixin implements EmissionLayer {
    @Shadow protected abstract boolean isPowered(EntityRenderState state);
    @Shadow protected abstract Identifier getTextureLocation();
    @Override public Emission mcvulkanrt$emission(LivingEntityRenderState state) {
        return state.isInvisible || !isPowered(state) ? Emission.NONE
                : new Emission(15, EmissionColors.texture(getTextureLocation()));
    }
}
