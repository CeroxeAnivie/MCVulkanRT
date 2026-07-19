package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.LevelChunkSectionRevision;

/** Owns the mutation generation used by renderer immutable source-page caching. */
@Mixin(value = LevelChunkSection.class, remap = false)
public abstract class LevelChunkSectionMixin implements LevelChunkSectionRevision {
    @Unique
    private long mcvulkanrt$contentRevision;

    @Inject(
            method = "setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;Z)"
                    + "Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterSetBlockState(
            int sectionX,
            int sectionY,
            int sectionZ,
            BlockState state,
            boolean checkThreading,
            CallbackInfoReturnable<BlockState> callbackInfo
    ) {
        /* Block states are registry-canonical; identity distinguishes a real palette mutation. */
        if (callbackInfo.getReturnValue() != state) {
            mcvulkanrt$contentRevision++;
        }
    }

    @Inject(
            method = "read(Lnet/minecraft/network/FriendlyByteBuf;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterRead(FriendlyByteBuf buffer, CallbackInfo callbackInfo) {
        /* Packet replacement mutates the existing palette even when its section object survives. */
        mcvulkanrt$contentRevision++;
    }

    @Override
    public long mcvulkanrt$contentRevision() {
        return mcvulkanrt$contentRevision;
    }
}
