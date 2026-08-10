package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIr;
import top.ceroxe.mcvulkanrt.integration.capture.RtRenderIrDiagnosticExporter;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureRuntime;
import top.ceroxe.mcvulkanrt.integration.capture.RtVanillaWorldFrameCapture;

/**
 * G1-only image oracle hook. It is deliberately separate from {@link LevelRendererMixin} so
 * the capture profile cannot acquire the production RT composition pass as an accidental side
 * effect. The frame is sampled after opaque terrain and before vanilla translucent terrain.
 */
@Mixin(LevelRenderer.class)
abstract class CaptureFirstLevelRendererMixin {
    @Shadow @Final private LevelTargetBundle targets;

    @Inject(
            method = "lambda$addMainPass$0",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/blaze3d/textures/GpuSampler;)V",
                    ordinal = 1
            )
    )
    private void mcvulkanrt$captureOpaqueWorldBeforeTranslucent(CallbackInfo callback) {
        if (targets.main != null) {
            RtRenderIr imageIr = RtTerrainCaptureRuntime.latestImageRenderIr();
            RtVanillaWorldFrameCapture.captureIfConfigured(targets.main.get(), imageIr);
            RtRenderIrDiagnosticExporter.dumpIfConfigured(imageIr);
        }
    }
}
