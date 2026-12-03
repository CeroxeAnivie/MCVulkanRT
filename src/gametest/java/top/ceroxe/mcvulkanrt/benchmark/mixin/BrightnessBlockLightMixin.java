package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.BlockLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.LightBrightnessChecks;

/** Switch only the vanilla propagation of the current brightness fixture's source. */
@Mixin(BlockLightEngine.class)
abstract class BrightnessBlockLightMixin {
    @Inject(method = "getEmission", at = @At("HEAD"), cancellable = true)
    private void mcvulkanrt$skipFixtureEmission(long position, BlockState state, CallbackInfoReturnable<Integer> result) {
        if (LightBrightnessChecks.suppressesVanillaEmission(position)) result.setReturnValue(0);
    }

    @Inject(method = "lambda$propagateLightSources$0", at = @At("HEAD"), cancellable = true)
    private void mcvulkanrt$skipFixturePropagation(BlockPos position, BlockState state, CallbackInfo callback) {
        if (LightBrightnessChecks.suppressesVanillaEmission(position.asLong())) callback.cancel();
    }
}
