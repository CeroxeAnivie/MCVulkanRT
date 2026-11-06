package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import top.ceroxe.mcvulkanrt.lighting.BlockParticleSource;

@Mixin(ClientLevel.class)
abstract class BlockParticleSourceMixin {
    @Redirect(method = "doAnimateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/Block;animateTick(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"))
    private void blockParticles(Block block, BlockState state, Level level, BlockPos pos, RandomSource random) {
        try (var source = BlockParticleSource.open((ClientLevel) level, state, pos)) {
            block.animateTick(state, level, pos, random);
        }
    }

    @Redirect(method = "doAnimateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/material/FluidState;animateTick(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"))
    private void fluidParticles(FluidState fluid, Level level, BlockPos pos, RandomSource random) {
        try (var source = BlockParticleSource.open((ClientLevel) level, level.getBlockState(pos), pos)) {
            fluid.animateTick(level, pos, random);
        }
    }
}
