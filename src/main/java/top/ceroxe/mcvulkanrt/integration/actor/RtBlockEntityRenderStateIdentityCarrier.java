package top.ceroxe.mcvulkanrt.integration.actor;

/** Primitive identity attached to one frame-local vanilla BlockEntityRenderState. */
public interface RtBlockEntityRenderStateIdentityCarrier {
    void mcvulkanrt$setBlockPos(long blockPos);
    long mcvulkanrt$blockPos();
}
