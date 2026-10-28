package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.lighting.ClientBlockLights;

@Mixin(LevelChunk.class)
abstract class BlockEmissionMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void emissionChanged(BlockPos position, BlockState state, int flags, CallbackInfoReturnable<BlockState> ci) {
        BlockState previous = ci.getReturnValue();
        if (previous != null && previous != state
                && ((LevelChunk)(Object)this).getLevel() instanceof ClientLevel level) {
            ClientBlockLights.changed(level, position, state);
            top.ceroxe.mcvulkanrt.medium.MediumWorld.changed(level,position);
        }
    }
}
