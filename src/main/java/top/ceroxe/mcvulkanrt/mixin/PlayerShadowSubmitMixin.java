package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.bridge.PlayerShadowPolicy;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;

@Mixin(EntityRenderDispatcher.class)
abstract class PlayerShadowSubmitMixin {
    @WrapMethod(method = "submit")
    private void playerScope(EntityRenderState state, CameraRenderState camera, double x, double y, double z,
            PoseStack pose, SubmitNodeCollector nodes, Operation<Void> original) {
        boolean previous = PlayerShadowPolicy.submit(EntityLightStates.owner(state));
        var previousOwner=top.ceroxe.mcvulkanrt.lighting.HeldItemLights.owner(EntityLightStates.owner(state));
        try { original.call(state, camera, x, y, z, pose, nodes); }
        finally { PlayerShadowPolicy.restoreSubmit(previous); top.ceroxe.mcvulkanrt.lighting.HeldItemLights.owner(previousOwner); }
    }
    @WrapOperation(method = "submit", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitShadow(Lcom/mojang/blaze3d/vertex/PoseStack;FLjava/util/List;)V"))
    private void nativeShadow(SubmitNodeCollector nodes, PoseStack pose, float radius,
            java.util.List<EntityRenderState.ShadowPiece> pieces, Operation<Void> original) {
        original.call(nodes, pose, radius, pieces);
    }
}
