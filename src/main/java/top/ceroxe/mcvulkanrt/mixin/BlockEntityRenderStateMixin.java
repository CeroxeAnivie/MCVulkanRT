package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import top.ceroxe.mcvulkanrt.integration.actor.RtBlockEntityRenderStateIdentityCarrier;

@Mixin(BlockEntityRenderState.class)
abstract class BlockEntityRenderStateMixin implements RtBlockEntityRenderStateIdentityCarrier {
    @Unique private long mcvulkanrt$blockPos = Long.MIN_VALUE;

    @Override public void mcvulkanrt$setBlockPos(long blockPos) { mcvulkanrt$blockPos = blockPos; }
    @Override public long mcvulkanrt$blockPos() { return mcvulkanrt$blockPos; }
}
