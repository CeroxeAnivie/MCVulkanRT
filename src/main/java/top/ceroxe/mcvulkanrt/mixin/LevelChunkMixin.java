package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** Emits only successful client-side content mutations from the authoritative LevelChunk. */
@Mixin(LevelChunk.class)
abstract class LevelChunkMixin {
    @Shadow
    public abstract Level getLevel();

    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void mcvulkanrt$afterBlockMutation(
            BlockPos pos,
            BlockState newState,
            int updateFlags,
            CallbackInfoReturnable<BlockState> callback
    ) {
        BlockState oldState = callback.getReturnValue();
        if (oldState == null || !(getLevel() instanceof ClientLevel)) return;
        McAuthorityObservers.emit(
                McAuthorityEventType.BLOCK_STATE_CHANGED,
                updateFlags,
                pos.asLong(),
                Block.getId(oldState),
                Block.getId(newState),
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }

    @Inject(method = "replaceBiomes", at = @At("RETURN"))
    private void mcvulkanrt$afterBiomeReplacement(FriendlyByteBuf buffer, CallbackInfo callback) {
        if (!(getLevel() instanceof ClientLevel)) return;
        McAuthorityObservers.emit(
                McAuthorityEventType.BIOME_DATA_REPLACED,
                0,
                ((LevelChunk) (Object) this).getPos().pack(),
                0L,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }
}
