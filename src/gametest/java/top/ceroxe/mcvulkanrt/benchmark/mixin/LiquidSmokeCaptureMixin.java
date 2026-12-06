package top.ceroxe.mcvulkanrt.benchmark.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.LiquidSmokeChecks;

final class LiquidSmokeCaptureMixin {
    private LiquidSmokeCaptureMixin() {}

    @Mixin(FeatureRenderDispatcher.PreparedFrame.class)
    static abstract class AfterTerrain {
        @Inject(method = "executeTranslucentAfterTerrain", at = @At("RETURN"))
        private void captureDepth(CallbackInfo ci) {
            LiquidSmokeChecks.captureDepth();
        }
    }

    @Mixin(LevelRenderer.class)
    static abstract class FinishWorld {
        // Read after all world composites, but before GameRenderer clears depth and draws the hand/HUD.
        @Inject(method = "render", at = @At("RETURN"), order = 2000)
        private void captureColor(CallbackInfo ci) {
            LiquidSmokeChecks.captureColor();
            top.ceroxe.mcvulkanrt.GlassSweepGameTest.captureWorld();
            top.ceroxe.mcvulkanrt.WaterSweepGameTest.captureWorld();
            top.ceroxe.mcvulkanrt.LampFaceGameTest.captureWorld();
        }
    }
}
