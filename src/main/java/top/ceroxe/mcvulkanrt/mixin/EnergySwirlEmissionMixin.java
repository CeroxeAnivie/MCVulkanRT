package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.entity.layers.EnergySwirlLayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.lighting.EmissionColors;
import top.ceroxe.mcvulkanrt.lighting.EmissionLayer;

@Mixin(EnergySwirlLayer.class)
abstract class EnergySwirlEmissionMixin implements EmissionLayer {
    @Shadow protected abstract boolean isPowered(EntityRenderState state);
    @Shadow protected abstract Identifier getTextureLocation();

    @Override public Emission mcvulkanrt$emission(LivingEntityRenderState state) {
        if (state.isInvisible || !isPowered(state)) return Emission.NONE;
        // Vanilla renders this layer with a 0.5 RGB tint and an energy-swirl texture.
        return new Emission(8,EmissionColors.texture(getTextureLocation()),.5f);
    }
}
