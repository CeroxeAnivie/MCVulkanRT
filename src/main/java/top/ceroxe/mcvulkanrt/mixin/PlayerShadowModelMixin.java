package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import top.ceroxe.mcvulkanrt.bridge.PlayerShadowPolicy;
import top.ceroxe.mcvulkanrt.bridge.FeatureIdentity;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;
import net.minecraft.client.renderer.entity.state.EntityRenderState;

@Mixin(ModelFeatureRenderer.class)
abstract class PlayerShadowModelMixin {
    @WrapMethod(method = "prepareModel")
    private void model(ModelFeatureRenderer.Submit<?> node, Operation<Void> original) {
        boolean previous = PlayerShadowPolicy.capture(node);
        var owner=node.state() instanceof EntityRenderState state?EntityLightStates.owner(state):null;
        var identity=FeatureIdentity.begin(owner,node.model(),node.renderType());
        try { original.call(node); }
        finally { FeatureIdentity.restore(identity);PlayerShadowPolicy.restoreCapture(previous); }
    }
}
