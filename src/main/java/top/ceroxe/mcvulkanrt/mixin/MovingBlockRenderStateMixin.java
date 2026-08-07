package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.block.MovingBlockRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtMovingBlockIdentityCarrier;
import top.ceroxe.mcvulkanrt.integration.transientstate.RtMovingBlockOwnerKind;

/** Carries a primitive authority key from vanilla submit to deferred final-vertex capture. */
@Mixin(MovingBlockRenderState.class)
abstract class MovingBlockRenderStateMixin implements RtMovingBlockIdentityCarrier {
    @Unique private RtMovingBlockOwnerKind mcvulkanrt$ownerKind = RtMovingBlockOwnerKind.UNKNOWN;
    @Unique private long mcvulkanrt$ownerKey;

    @Override
    public void mcvulkanrt$setMovingBlockOwner(RtMovingBlockOwnerKind kind, long ownerKey) {
        if (kind == null || kind == RtMovingBlockOwnerKind.UNKNOWN || ownerKey == Long.MIN_VALUE) {
            throw new IllegalArgumentException("moving-block owner identity is invalid");
        }
        mcvulkanrt$ownerKind = kind;
        mcvulkanrt$ownerKey = ownerKey;
    }

    @Override
    public RtMovingBlockOwnerKind mcvulkanrt$movingBlockOwnerKind() {
        return mcvulkanrt$ownerKind;
    }

    @Override
    public long mcvulkanrt$movingBlockOwnerKey() {
        return mcvulkanrt$ownerKey;
    }
}
