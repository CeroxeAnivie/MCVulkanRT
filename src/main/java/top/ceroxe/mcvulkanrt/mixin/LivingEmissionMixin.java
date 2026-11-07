package top.ceroxe.mcvulkanrt.mixin;
import java.util.function.Function;
import net.minecraft.resources.Identifier;
import net.minecraft.client.renderer.entity.layers.LivingEntityEmissiveLayer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import org.spongepowered.asm.mixin.*;
import top.ceroxe.mcvulkanrt.lighting.*;
@Mixin(LivingEntityEmissiveLayer.class)
abstract class LivingEmissionMixin implements EmissionLayer {
    @Shadow @Final private Function<LivingEntityRenderState,Identifier> textureProvider;
    @Shadow @Final private LivingEntityEmissiveLayer.AlphaFunction<LivingEntityRenderState> alphaFunction;
    @Shadow @Final private boolean alwaysVisible;
    @Override public EmissionLayer.Emission mcvulkanrt$emission(LivingEntityRenderState state) {
        if(state.isInvisible && !alwaysVisible) return EmissionLayer.Emission.NONE;
        float alpha=alphaFunction.apply(state,state.ageInTicks);
        return alpha<=0 ? EmissionLayer.Emission.NONE : EmissionLayer.Emission.alpha(alpha,EmissionColors.texture(textureProvider.apply(state)));
    }
}
