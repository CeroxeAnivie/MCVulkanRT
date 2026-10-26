package top.ceroxe.mcvulkanrt.mixin;
import net.minecraft.client.renderer.entity.layers.BreezeEyesLayer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.*;
import top.ceroxe.mcvulkanrt.lighting.*;
@Mixin(BreezeEyesLayer.class)
abstract class BreezeEmissionMixin implements EmissionLayer {
    @Shadow @Final private static RenderType BREEZE_EYES;
    @Override public EmissionLayer.Emission mcvulkanrt$emission(LivingEntityRenderState state) {
        return state.isInvisible ? EmissionLayer.Emission.NONE : new EmissionLayer.Emission(8,EmissionColors.renderType(BREEZE_EYES));
    }
}
