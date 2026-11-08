package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.lighting.EntityLightStates;
import top.ceroxe.mcvulkanrt.lighting.HeldItemLights;

@Mixin(ItemInHandLayer.class)
abstract class EquippedItemLightMixin {
    @Redirect(method = "submitArmWithItem", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/item/ItemStackRenderState;submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"))
    private void capture(ItemStackRenderState model, PoseStack pose, SubmitNodeCollector submits, int light, int overlay, int outline,
            ArmedEntityRenderState state, ItemStackRenderState outerModel, ItemStack stack, HumanoidArm arm,
            PoseStack outerPose, SubmitNodeCollector outerSubmits, int outerLight) {
        HeldItemLights.capture(EntityLightStates.owner(state), arm == state.mainArm ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND,
                stack, model, pose, false);
        model.submit(pose, submits, light, overlay, outline);
    }
}
