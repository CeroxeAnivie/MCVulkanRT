package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import top.ceroxe.mcvulkanrt.lighting.*;

@Mixin(HumanoidArmorLayer.class)
abstract class EquipmentLightMixin {
    @WrapMethod(method="renderArmorPiece")
    private void armor(PoseStack pose,SubmitNodeCollector nodes,ItemStack item,EquipmentSlot slot,int light,HumanoidRenderState state,Operation<Void> original){
        var previous=EquipmentLightCapture.submit(EntityLightStates.owner(state),slot,item);
        try{original.call(pose,nodes,item,slot,light,state);}finally{EquipmentLightCapture.restoreSubmit(previous);}
    }
}
