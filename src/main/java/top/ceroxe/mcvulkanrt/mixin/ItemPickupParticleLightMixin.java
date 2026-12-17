package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.particle.ItemPickupParticle;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemClusterRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import top.ceroxe.mcvulkanrt.lighting.ItemPickupLight;

@Mixin(ItemPickupParticle.class)
abstract class ItemPickupParticleLightMixin implements ItemPickupLight {
    @Shadow @Final private Entity target;
    @Shadow @Final protected EntityRenderState itemRenderState;
    @Shadow protected int life;
    @Shadow protected double targetX,targetY,targetZ,targetXOld,targetYOld,targetZOld;

    @Override public ItemStackRenderState mcvulkanrt$itemModel(){
        return itemRenderState instanceof ItemClusterRenderState item?item.item:null;
    }
    @Override public Entity mcvulkanrt$target(){return target;}
    @Override public Vec3 mcvulkanrt$position(float partial){
        float t=(life+partial)/3f;t*=t;
        double x=net.minecraft.util.Mth.lerp(t,itemRenderState.x,net.minecraft.util.Mth.lerp(partial,targetXOld,targetX));
        double y=net.minecraft.util.Mth.lerp(t,itemRenderState.y,net.minecraft.util.Mth.lerp(partial,targetYOld,targetY));
        double z=net.minecraft.util.Mth.lerp(t,itemRenderState.z,net.minecraft.util.Mth.lerp(partial,targetZOld,targetZ));
        return new Vec3(x,y,z);
    }
}
