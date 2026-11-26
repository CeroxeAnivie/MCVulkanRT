package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;
import top.ceroxe.mcvulkanrt.lighting.IntrinsicLightProbe;

@Mixin(EntityRenderer.class)
abstract class EntityLightMixin {
    @Inject(method="createRenderState(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;", at=@At("RETURN"))
    private void retainNativeState(Entity entity, float partial, CallbackInfoReturnable<EntityRenderState> result) {
        EntityLightStates.capture(this, entity, partial, result.getReturnValue());
    }
    @Inject(method="extractShadow", at=@At("HEAD"), cancellable=true)
    private void skipVanillaGroundShadow(EntityRenderState state, Minecraft client, Level level, CallbackInfo ci) {
        // Skip only vanilla's ground decal; RT uses submitted entity geometry instead.
        if (EntityLightStates.replacesGroundShadow(level) || EntityLightStates.queryActive()) {
            state.shadowPieces.clear();
            state.shadowRadius = 0;
            ci.cancel();
        }
    }
    @Inject(method="getBlockLightLevel", at=@At("HEAD"), cancellable=true)
    private void intrinsic(Entity entity, BlockPos position, CallbackInfoReturnable<Integer> result) {
        if (IntrinsicLightProbe.active()) result.setReturnValue(entity.isOnFire() ? 15 : 0);
    }
}
