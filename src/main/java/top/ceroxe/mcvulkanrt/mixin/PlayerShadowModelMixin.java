package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import top.ceroxe.mcvulkanrt.bridge.PlayerShadowPolicy;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;
import net.minecraft.client.renderer.entity.state.EntityRenderState;

@Mixin(ModelFeatureRenderer.class)
abstract class PlayerShadowModelMixin {
    @WrapMethod(method = "prepareModel")
    private void model(ModelFeatureRenderer.Submit<?> node, Operation<Void> original) {
        boolean previous = PlayerShadowPolicy.capture(node);
        var light=top.ceroxe.mcvulkanrt.lighting.EquipmentLightCapture.capture(node);
        var owner=node.state() instanceof EntityRenderState state?EntityLightStates.owner(state):null;
        var rigid=top.ceroxe.mcvulkanrt.bridge.ModelPartGeometry.begin(node);
        try { original.call(node); }
        finally { top.ceroxe.mcvulkanrt.bridge.ModelPartGeometry.end(rigid); top.ceroxe.mcvulkanrt.lighting.EquipmentLightCapture.restoreCapture(light); PlayerShadowPolicy.restoreCapture(previous); }
    }
}
