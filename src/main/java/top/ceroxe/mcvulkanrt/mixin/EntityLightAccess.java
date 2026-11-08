package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(EntityRenderer.class)
public interface EntityLightAccess {
    @Invoker("getBlockLightLevel") int mcvulkanrt$intrinsicLight(Entity entity, BlockPos position);
}
