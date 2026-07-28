package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import top.ceroxe.mcvulkanrt.integration.actor.RtEntityRenderStateIdentityCarrier;

/** Adds a primitive frame identity without any side map or retained Entity reference. */
@Mixin(EntityRenderState.class)
abstract class EntityRenderStateMixin implements RtEntityRenderStateIdentityCarrier {
    @Unique private int mcvulkanrt$entityId = -1;

    @Override
    public void mcvulkanrt$setEntityId(int entityId) {
        if (entityId < 0) throw new IllegalArgumentException("entity id must be non-negative");
        mcvulkanrt$entityId = entityId;
    }

    @Override
    public int mcvulkanrt$entityId() {
        return mcvulkanrt$entityId;
    }
}
