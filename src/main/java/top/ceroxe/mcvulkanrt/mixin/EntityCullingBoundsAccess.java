package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(EntityRenderer.class)
interface EntityCullingBoundsAccess {
    @Invoker("affectedByCulling") boolean mcvulkanrt$affectedByCulling(Entity entity);
    @Invoker("getBoundingBoxForCulling") AABB mcvulkanrt$cullingBounds(Entity entity);
}
