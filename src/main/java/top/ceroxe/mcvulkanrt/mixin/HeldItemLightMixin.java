package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.lighting.HeldItemLights;

@Mixin(ItemInHandRenderer.class)
abstract class HeldItemLightMixin {
    @Redirect(method = "renderItem", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/item/ItemStackRenderState;submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"))
    private void capture(ItemStackRenderState model, PoseStack pose, SubmitNodeCollector submits, int light, int overlay, int outline,
            LivingEntity entity, ItemStack stack, ItemDisplayContext display, PoseStack outerPose, SubmitNodeCollector outerSubmits, int outerLight) {
        var arm = display == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND ? HumanoidArm.RIGHT : HumanoidArm.LEFT;
        HeldItemLights.capture(entity, arm == entity.getMainArm() ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND, stack, model, pose, true);
        model.submit(pose, submits, light, overlay, outline);
    }
}
