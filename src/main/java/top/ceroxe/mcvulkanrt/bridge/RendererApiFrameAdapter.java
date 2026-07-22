package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.bridge.runtime.FrameFacts;
import top.ceroxe.mcvulkanrt.renderer.CameraRayMath;
import top.ceroxe.mcvulkanrt.renderer.RendererFrameState;
import top.ceroxe.mcvulkanrt.renderer.api.CameraState;
import top.ceroxe.mcvulkanrt.renderer.api.EnvironmentState;
import top.ceroxe.mcvulkanrt.renderer.api.DistanceFogState;
import top.ceroxe.mcvulkanrt.renderer.api.LightmapState;
import top.ceroxe.mcvulkanrt.renderer.api.TextureSamplingState;

import java.util.Objects;

/** Converts one immutable host-frame snapshot into the renderer's public frame contract. */
final class RendererApiFrameAdapter {
    private RendererApiFrameAdapter() {
    }

    /**
     * Returns {@code null} until every fact required for an exact frame is authoritative.
     *
     * <p>The legacy camera diagnostic may substitute a conventional FOV when projection state is
     * absent. A replacement renderer cannot: a guessed projection produces a stable but spatially
     * wrong image that later shading fixes cannot repair.</p>
     */
    static FrameFacts adapt(
            RendererFrameState frame,
            LightmapState lightmap,
            DistanceFogState fog
    ) {
        return adapt(frame, lightmap, fog, TextureSamplingState.pixelStable());
    }

    static FrameFacts adapt(
            RendererFrameState frame,
            LightmapState lightmap,
            DistanceFogState fog,
            TextureSamplingState textureSampling
    ) {
        if (frame == null || !frame.valid() || lightmap == null || fog == null || textureSampling == null) {
            return null;
        }
        CameraRayMath.RayScale rayScale;
        try {
            rayScale = CameraRayMath.rayScale(frame, frame.targetWidth(), frame.targetHeight());
        } catch (IllegalArgumentException invalidProjection) {
            return null;
        }
        if (!rayScale.horizontalFromProjection() || !rayScale.verticalFromProjection()) {
            return null;
        }
        CameraState camera = new CameraState(
                frame.cameraX(), frame.cameraY(), frame.cameraZ(),
                frame.cameraForwardX(), frame.cameraForwardY(), frame.cameraForwardZ(),
                frame.cameraRightX(), frame.cameraRightY(), frame.cameraRightZ(),
                frame.cameraUpX(), frame.cameraUpY(), frame.cameraUpZ(),
                rayScale.horizontalTan(), rayScale.verticalTan()
        );
        // LIGHTMAP_MODULATED materials bypass renderer-owned PBR lighting. Neutral environment
        // facts are explicit here until the separate Vanilla fog/medium contract is complete.
        return new FrameFacts(
                frame.targetWidth(), frame.targetHeight(), camera, EnvironmentState.neutral(),
                Objects.requireNonNull(lightmap, "lightmap"), Objects.requireNonNull(fog, "fog"),
                Objects.requireNonNull(textureSampling, "textureSampling")
        );
    }
}
