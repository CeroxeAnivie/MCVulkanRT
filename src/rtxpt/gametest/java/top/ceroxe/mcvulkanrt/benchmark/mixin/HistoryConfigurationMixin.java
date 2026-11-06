package top.ceroxe.mcvulkanrt.benchmark.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.renderer.TerrainRenderer;
import top.ceroxe.rt.renderer.api.FrameReconstructionOptions;
import top.ceroxe.rt.renderer.api.DenoisingOptions;
import top.ceroxe.rt.renderer.api.RendererConfig;

/** Diagnostic test mod only: select DLAA before the native session is created. */
@Mixin(value = TerrainRenderer.class, remap = false)
abstract class HistoryConfigurationMixin {
    @Inject(method = "configuration()Ltop/ceroxe/rt/renderer/api/RendererConfig;", at = @At("RETURN"), cancellable = true)
    private static void nativeHistoryControl(CallbackInfoReturnable<RendererConfig> result) {
        if (!Boolean.getBoolean("mcvulkanrt.rtxptHistoryProbe")) return;
        var config = result.getReturnValue();
        var reconstruction = config.frameReconstruction().toBuilder().fallback(FrameReconstructionOptions.Fallback.NONE);
        if (Boolean.getBoolean("mcvulkanrt.rtxptHistoryNative"))
            reconstruction.mode(FrameReconstructionOptions.Mode.NATIVE_ANTI_ALIASING);
        var builder = config.copyBuilder().frameReconstruction(reconstruction.build());
        if (System.getProperty("mcvulkanrt.rtxptHistoryProfile", "quality").equals("sr"))
            builder.denoising(config.denoising().toBuilder().strategy(DenoisingOptions.Strategy.RESPONSIVE)
                    .builtInTemporalFallback(false).build());
        result.setReturnValue(builder.build());
    }
}
