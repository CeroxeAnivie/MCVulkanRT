package top.ceroxe.mcvulkanrt.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.Display;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.lighting.HeldItemLights;

@Mixin(ItemStackRenderState.class)
abstract class SubmittedItemLightMixin {
    @Inject(method="submit",at=@At("HEAD"))
    private void center(PoseStack pose,SubmitNodeCollector nodes,int light,int overlay,int outline,CallbackInfo ci){
        var owner=HeldItemLights.submittingOwner();ItemStack stack;
        if(owner instanceof ItemEntity item)stack=item.getItem();
        else if(owner instanceof ItemFrame frame)stack=frame.getItem();
        else if(owner instanceof Display.ItemDisplay display&&display.itemRenderState()!=null)stack=display.itemRenderState().itemStack();
        else return;
        HeldItemLights.capture(owner,EquipmentSlot.MAINHAND,stack,(ItemStackRenderState)(Object)this,pose,false);
    }
}
