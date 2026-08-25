package top.ceroxe.mcvulkanrt.mixin.opengl;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.renderer.RtCaptureCoordinator;
import top.ceroxe.mcvulkanrt.renderer.RendererApiRuntime;
import top.ceroxe.mcvulkanrt.bridge.ModelViewCaptureRelay;
import top.ceroxe.mcvulkanrt.semantic.SemanticViewState;

/**
 * Delimits the exact vanilla world interval. The RT consumer can replace only this interval;
 * hand rendering, screen effects, item outlines and the GUI continue through vanilla code.
 */
@Mixin(GameRenderer.class)
public abstract class MCVulkanRTRenderLevelMixin {
    private static final Logger LOGGER = LoggerFactory.getLogger("MCVulkanRT/G2Boundary");
    private static final boolean HIGH_OBSERVATION = Boolean.getBoolean("mcvulkanrt.semantic.audit");
    private static long renderLevelCalls;
    private static long boundarySkips;

    @Inject(method = "renderLevel", at = @At("HEAD"), remap = true)
    private void mcvulkanrt$beginWorldCapture(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        RtCaptureCoordinator coordinator = RtCaptureCoordinator.get();
        long call = ++renderLevelCalls;
        if (!coordinator.enabled()) {
            observeBoundary("renderLevel-begin", call, "coordinator=disabled");
            return;
        }
        if (coordinator.enabled()) {
            GameRenderer renderer = (GameRenderer)(Object)this;
            SemanticViewState view = captureView(renderer);
            // GameRenderer.extract deliberately leaves the camera state uninitialized during
            // startup/menu frames.  Do not open a world capture interval for such a frame: an
            // empty interval is not a captured world and must not become a readiness rejection.
            if (view != null) {
                RendererApiRuntime.current().worldFrameBegin();
                coordinator.beginWorldFrame(view);
                if (HIGH_OBSERVATION) {
                    observeBoundary("renderLevel-begin", call,
                            "view=accepted active=" + coordinator.worldCaptureActive()
                                    + " sequence=" + coordinator.activeWorldSequence());
                }
            } else {
                observeBoundary("renderLevel-begin", call, "view=unavailable");
            }
        }
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V",
            shift = At.Shift.AFTER), remap = true)
    private void mcvulkanrt$finishWorldCapture(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        captureFinalEnvironment((GameRenderer)(Object)this);
        finishWorldCapture();
    }

    @Inject(method = "renderLevel", at = @At("RETURN"), remap = true)
    private void mcvulkanrt$finishWorldCaptureOnReturn(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        captureFinalEnvironment((GameRenderer)(Object)this);
        finishWorldCapture();
    }

    /** Reads the post-FogRenderer.setupFog camera facts at the exact world interval boundary. */
    private static void captureFinalEnvironment(GameRenderer renderer) {
        var state = renderer.gameRenderState().levelRenderState.cameraRenderState;
        if (state == null || state.fogData == null || state.fogType == null || state.fogData.color == null) {
            return;
        }
        var fog = state.fogData;
        RtCaptureCoordinator.get().publishCapturedEnvironment(
                new top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState(
                        state.fogType.name(), fog.color.x(), fog.color.y(), fog.color.z(), fog.color.w(),
                        fog.environmentalStart, fog.environmentalEnd, fog.renderDistanceStart,
                        fog.renderDistanceEnd, fog.skyEnd, fog.cloudEnd));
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
            if (HIGH_OBSERVATION) {
                observeBoundary("renderLevel-end", renderLevelCalls,
                        "activeAfter=" + coordinator.worldCaptureActive()
                                + " sequence=" + coordinator.activeWorldSequence());
            }
        } else if (coordinator.enabled()) {
            if (HIGH_OBSERVATION) {
                observeBoundary("renderLevel-end", ++boundarySkips,
                        "active=false sequence=" + coordinator.activeWorldSequence());
            }
        }
    }

    private static SemanticViewState captureView(GameRenderer renderer) {
        Camera camera = renderer.mainCamera();
        CameraRenderState state = renderer.gameRenderState().levelRenderState.cameraRenderState;
        if (state == null) return null;
        if (state.pos == null || state.projectionMatrix == null || state.viewRotationMatrix == null
                || !state.initialized) {
            return null;
        }
        if (!Float.isFinite(camera.getFov()) || camera.getFov() <= 0.0f
                || !Float.isFinite(state.depthFar) || state.depthFar <= 0.0f) return null;
        Matrix4f view = new Matrix4f(state.viewRotationMatrix);
        Matrix4f projection = new Matrix4f(state.projectionMatrix);
        Matrix4f viewProjection = new Matrix4f(projection).mul(view);
        float[] viewValues = new float[16];
        float[] viewProjectionValues = new float[16];
        float[] projectionValues = new float[16];
        view.get(viewValues);
        viewProjection.get(viewProjectionValues);
        projection.get(projectionValues);
        float[] modelViewValues = new float[16];
        // LevelRenderer receives this exact matrix as an argument immediately before the world
        // command stream.  The boundary mixin replaces this provisional value before sealing;
        // using the camera rotation here is only the pre-command bootstrap, never the published
        // frame fact.
        for (int index = 0; index < modelViewValues.length; ++index) {
            modelViewValues[index] = viewValues[index];
        }
        var fog = state.fogData;
        var environment = fog == null || state.fogType == null || fog.color == null
                ? top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState.unavailable()
                : new top.ceroxe.mcvulkanrt.semantic.SemanticEnvironmentState(
                        state.fogType.name(), fog.color.x(), fog.color.y(), fog.color.z(), fog.color.w(),
                        fog.environmentalStart, fog.environmentalEnd, fog.renderDistanceStart,
                        fog.renderDistanceEnd, fog.skyEnd, fog.cloudEnd);
        var target = renderer.mainRenderTarget();
        return new SemanticViewState(state.pos.x, state.pos.y, state.pos.z,
                state.xRot, state.yRot, camera.getFov(), state.depthFar,
                camera.getFluidInCamera().name(), camera.isDetached(), modelViewValues,
                SemanticViewState.MatrixLayout.COLUMN_MAJOR, viewValues,
                viewProjectionValues, projectionValues, SemanticViewState.DepthConvention.NEGATIVE_ONE_TO_ONE,
                SemanticViewState.FramebufferOrigin.LOWER_LEFT,
                new SemanticViewState.Viewport(0, 0, target.width, target.height, 0.0, 1.0), environment);
    }

    private static void observeBoundary(String boundary, long observation, String detail) {
        if (!HIGH_OBSERVATION) return;
        if (observation > 4L && (observation & (observation - 1L)) != 0L) return;
        LOGGER.info("G2 world boundary={} observation={} {}", boundary, observation, detail);
    }
}
