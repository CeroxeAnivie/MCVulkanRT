package top.ceroxe.mcvulkanrt.lighting;

import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

public interface ItemPickupLight {
    ItemStackRenderState mcvulkanrt$itemModel();
    Entity mcvulkanrt$target();
    Vec3 mcvulkanrt$position(float partialTick);
}
