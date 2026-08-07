package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Primitive identity attached to one frame-local vanilla MovingBlockRenderState by Mixin. */
public interface RtMovingBlockIdentityCarrier {
    void mcvulkanrt$setMovingBlockOwner(RtMovingBlockOwnerKind kind, long ownerKey);

    RtMovingBlockOwnerKind mcvulkanrt$movingBlockOwnerKind();

    long mcvulkanrt$movingBlockOwnerKey();
}
