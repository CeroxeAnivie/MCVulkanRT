package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.WaterfallCoverage;
import top.ceroxe.mcvulkanrt.bridge.LiquidMedia;

final class WaterfallCoverageMixin {
    private WaterfallCoverageMixin() {}

    @Mixin(value = LiquidMedia.class, remap = false)
    static abstract class World {
        // The world composite is complete; endFrame has not cleared the borrowed mask yet.
        @Inject(method = "endFrame", at = @At("HEAD"))
        private static void beforeRelease(CallbackInfo ci) { WaterfallCoverage.worldFinished(); }
    }

    @Mixin(Minecraft.class)
    static abstract class Display {
        @Inject(method = "renderFrame", at = @At("HEAD"))
        private void beginPresentation(CallbackInfo ci) { WaterfallCoverage.newDisplayFrame(); }

        @Inject(method = "renderFrame", at = @At(value = "INVOKE",
                target = "Lcom/mojang/blaze3d/systems/GpuSurface;present()V", shift = At.Shift.AFTER))
        private void afterPresent(CallbackInfo ci) { WaterfallCoverage.presented(); }
    }
}
