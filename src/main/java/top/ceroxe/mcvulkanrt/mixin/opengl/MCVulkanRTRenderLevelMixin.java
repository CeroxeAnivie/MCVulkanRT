package top.ceroxe.mcvulkanrt.mixin.opengl;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.renderer.CapturedViewState;
import top.ceroxe.mcvulkanrt.renderer.RtCaptureCoordinator;
import top.ceroxe.mcvulkanrt.renderer.RendererApiRuntime;

/**
 * Delimits the exact vanilla world interval. The RT consumer can replace only this interval;
 * hand rendering, screen effects, item outlines and the GUI continue through vanilla code.
 */
@Mixin(GameRenderer.class)
public abstract class MCVulkanRTRenderLevelMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"), remap = true)
    private void mcvulkanrt$beginWorldCapture(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        RtCaptureCoordinator coordinator = RtCaptureCoordinator.get();
        if (coordinator.enabled()) {
            GameRenderer renderer = (GameRenderer)(Object)this;
            CapturedViewState view = captureView(renderer);
            // GameRenderer.extract deliberately leaves the camera state uninitialized during
            // startup/menu frames.  Do not open a world capture interval for such a frame: an
            // empty interval is not a captured world and must not become a readiness rejection.
            if (view != null) {
                RendererApiRuntime.current().worldFrameBegin();
                coordinator.beginWorldFrame(view);
            }
        }
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            shift = At.Shift.AFTER), remap = true)
    private void mcvulkanrt$finishWorldCapture(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        finishWorldCapture();
    }

    @Inject(method = "renderLevel", at = @At("RETURN"), remap = true)
    private void mcvulkanrt$finishWorldCaptureOnReturn(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        finishWorldCapture();
    }

    private void finishWorldCapture() {
        RtCaptureCoordinator coordinator = RtCaptureCoordinator.get();
        // The return hook is a failure-path guard. It must not publish a second snapshot after
        // the precise LevelRenderer return boundary has already handed the first one to RT.
        if (coordinator.enabled() && coordinator.worldCaptureActive()) {
            GameRenderer renderer = (GameRenderer)(Object)this;
            var target = renderer.mainRenderTarget();
            coordinator.endWorldFrame(target.width, target.height);
            RendererApiRuntime.current().worldFrameReady();
        }
    }

    private static CapturedViewState captureView(GameRenderer renderer) {
        Camera camera = renderer.mainCamera();
        CameraRenderState state = renderer.gameRenderState().levelRenderState.cameraRenderState;
        if (state == null || state.pos == null || state.projectionMatrix == null
                || state.viewRotationMatrix == null || !state.initialized
                || !Float.isFinite(camera.getFov()) || camera.getFov() <= 0.0f
                || !Float.isFinite(state.depthFar) || state.depthFar <= 0.0f) {
            return null;
        }
        Matrix4f view = new Matrix4f(state.viewRotationMatrix);
        Matrix4f viewProjection = new Matrix4f(state.projectionMatrix).mul(view);
        float[] viewValues = new float[16];
        float[] viewProjectionValues = new float[16];
        view.get(viewValues);
        viewProjection.get(viewProjectionValues);
        return new CapturedViewState(state.pos.x, state.pos.y, state.pos.z,
                state.xRot, state.yRot, camera.getFov(), state.depthFar,
                camera.getFluidInCamera().name(), camera.isDetached(), viewValues, viewProjectionValues);
    }
}
