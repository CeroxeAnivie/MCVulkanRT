package top.ceroxe.mcvulkanrt.integration.actor;

/** Primitive identity attached to one frame-local vanilla EntityRenderState by Mixin. */
public interface RtEntityRenderStateIdentityCarrier {
    void mcvulkanrt$setEntityId(int entityId);
    int mcvulkanrt$entityId();
}
