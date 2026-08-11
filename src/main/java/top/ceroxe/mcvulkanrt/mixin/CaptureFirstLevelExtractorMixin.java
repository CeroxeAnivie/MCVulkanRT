package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.multiplayer.ClientLevel;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureReporter;
import top.ceroxe.mcvulkanrt.integration.capture.RtTerrainCaptureRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtPersistentSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.scene.RtDynamicSceneRuntime;
import top.ceroxe.mcvulkanrt.integration.api.RtRendererApiSceneRuntime;

/**
 * Capture-first G0 frame boundary. It intentionally contains no actor, semantic, API, or RT
 * owner. Keeping this seam separate from the historical LevelExtractor mixin makes the G0 smoke
 * profile prove only camera causality and CPU terrain capture.
 */
@Mixin(LevelExtractor.class)
abstract class CaptureFirstLevelExtractorMixin {
    @Unique
    private final Matrix4f mcvulkanrt$viewProjectionScratch = new Matrix4f();

    @Unique
    private final float[] mcvulkanrt$viewProjectionValues = new float[16];

    @Shadow
    private LevelRenderState levelRenderState;

    @Inject(method = "setLevel", at = @At("RETURN"))
    private void mcvulkanrt$resetCaptureRegistry(ClientLevel level, CallbackInfo callback) {
        RtTerrainCaptureRuntime.reset();
        RtTerrainCaptureReporter.reset();
        RtPersistentSceneRuntime.reset();
        RtDynamicSceneRuntime.reset();
        RtRendererApiSceneRuntime.reset();
    }

    @Inject(method = "extract", at = @At("HEAD"))
    private void mcvulkanrt$beginCaptureFrame(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callback
    ) {
        RtTerrainCaptureRuntime.beginFrame();
    }

    @Inject(method = "extract", at = @At("RETURN"))
    private void mcvulkanrt$captureCameraAndReport(
            DeltaTracker deltaTracker,
            Camera camera,
            float deltaPartialTick,
            CallbackInfo callback
    ) {
        CameraRenderState cameraState = levelRenderState.cameraRenderState;
        if (cameraState.initialized) {
            // Extraction is a render-thread operation. Reusing the instance-local JOML matrix
            // and destination array removes two allocations from every camera sample while
            // preserving the exact projection * view-rotation multiplication order.
            float[] viewProjection = mcvulkanrt$viewProjectionScratch
                    .set(cameraState.projectionMatrix)
                    .mul(cameraState.viewRotationMatrix)
                    .get(mcvulkanrt$viewProjectionValues);
            var position = camera.position();
            RtTerrainCaptureRuntime.captureCamera(
                    viewProjection, position.x(), position.y(), position.z()
            );
        } else {
            RtTerrainCaptureRuntime.deferCameraNotInitialized();
        }
        var imageIr = RtTerrainCaptureRuntime.latestImageRenderIr();
        RtPersistentSceneRuntime.submit(imageIr);
        RtDynamicSceneRuntime.submit(imageIr);
        if (RtRendererApiSceneRuntime.enabled()) RtRendererApiSceneRuntime.submit();
        RtTerrainCaptureReporter.reportIfDue();
    }
}
