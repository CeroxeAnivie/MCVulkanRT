package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.lighting.IntrinsicLightProbe;

@Mixin(EntityRenderer.class)
abstract class EntityLightMixin {
    @Inject(method="getBlockLightLevel", at=@At("HEAD"), cancellable=true)
    private void intrinsic(Entity entity, BlockPos position, CallbackInfoReturnable<Integer> result) {
        if (IntrinsicLightProbe.active()) result.setReturnValue(entity.isOnFire() ? 15 : 0);
    }
}
