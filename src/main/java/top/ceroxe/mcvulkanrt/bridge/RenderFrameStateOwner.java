package top.ceroxe.mcvulkanrt.bridge;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeCameraRaycastProbe;
import top.ceroxe.mcvulkanrt.diagnostics.SmokeRtRayCoverageProbe;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameEnvironment;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.api.TextureSamplingState;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Canonical owner of the latest Minecraft camera/frame publication. */
final class RenderFrameStateOwner {
    @FunctionalInterface
    interface AcceptedFrameObserver {
        void accept(
                RendererFrameState frameState,
                CameraRenderState cameraState,
                Matrix4fc levelModelViewMatrix,
                TextureSamplingState textureSampling
        );
    }

    private final RenderObservationDispatch dispatch;
    private final AcceptedFrameObserver acceptedFrameObserver;
    private final AtomicLong nextSequence = new AtomicLong();
    private final AtomicReference<RendererFrameState> latest =
            new AtomicReference<>(RendererFrameState.unavailable());

    RenderFrameStateOwner(RenderObservationDispatch dispatch, AcceptedFrameObserver acceptedFrameObserver) {
        this.dispatch = Objects.requireNonNull(dispatch, "dispatch");
        this.acceptedFrameObserver = Objects.requireNonNull(acceptedFrameObserver, "acceptedFrameObserver");
    }

    void observe(
            CameraRenderState cameraState,
            Matrix4fc levelModelViewMatrix,
            int targetWidth,
            int targetHeight,
            RendererFrameEnvironment environment,
            boolean renderBlockOutline,
            boolean renderBlockEntities,
            TextureSamplingState textureSampling
    ) {
        Objects.requireNonNull(textureSampling, "textureSampling");
        long sequence = nextSequence.incrementAndGet();
        if (cameraState == null || targetWidth <= 0 || targetHeight <= 0) {
            publishUnavailable(sequence, "levelRendererFrameState.unavailable");
            return;
        }

        Vec3 cameraPos = cameraState.pos;
        MinecraftCameraBasis basis = MinecraftCameraBasis.fromOrientation(cameraState.orientation);
        Matrix4fc projection = cameraState.projectionMatrix;
        if (cameraPos == null || basis == null || projection == null) {
            publishUnavailable(sequence, "levelRendererFrameState.missingCamera");
            return;
        }

        RendererFrameState frameState = new RendererFrameState(
                sequence,
                true,
                targetWidth,
                targetHeight,
                cameraPos.x, cameraPos.y, cameraPos.z,
                cameraState.xRot, cameraState.yRot,
                basis.forward().x(), basis.forward().y(), basis.forward().z(),
                basis.right().x(), basis.right().y(), basis.right().z(),
                basis.up().x(), basis.up().y(), basis.up().z(),
                projection.m00(), projection.m11(), projection.m22(),
                projection.m23(), projection.m32(), projection.m33(),
                CameraMediumResolver.resolve(cameraPos),
                environment,
                renderBlockOutline,
                renderBlockEntities
        );
        latest.set(frameState);
        acceptedFrameObserver.accept(frameState, cameraState, levelModelViewMatrix, textureSampling);
        SmokeCameraRaycastProbe.afterFrameState(frameState);
        SmokeRtRayCoverageProbe.recordFrameState(frameState);
        dispatch.observeFrame("levelRendererFrameState", renderer -> renderer.onObservedLevelFrameState(frameState));
    }

    RendererFrameState latest() {
        return latest.get();
    }

    void reset() {
        latest.set(RendererFrameState.unavailable());
    }

    private void publishUnavailable(long sequence, String hookName) {
        RendererFrameState unavailable = RendererFrameState.unavailable(sequence);
        latest.set(unavailable);
        dispatch.observeFrame(hookName, renderer -> renderer.onObservedLevelFrameState(unavailable));
    }
}
