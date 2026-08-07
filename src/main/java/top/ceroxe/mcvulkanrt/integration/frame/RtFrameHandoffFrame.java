package top.ceroxe.mcvulkanrt.integration.frame;

import java.util.Objects;
import top.ceroxe.rt.renderer.api.CameraState;
import top.ceroxe.rt.renderer.api.DepthProjectionState;
import top.ceroxe.rt.renderer.api.DistanceFogState;
import top.ceroxe.rt.renderer.api.EnvironmentState;
import top.ceroxe.rt.renderer.api.LightmapState;

/** Immutable camera/environment half-frame retained until its exact G11 revision is accepted. */
record RtFrameHandoffFrame(
        long ownerThreadId,
        long environmentLevelEpoch,
        long environmentRevision,
        int width,
        int height,
        CameraState camera,
        EnvironmentState environment,
        LightmapState lightmap,
        DistanceFogState fog,
        DepthProjectionState depthProjection
) {
    RtFrameHandoffFrame {
        if (ownerThreadId <= 0L || environmentLevelEpoch <= 0L
                || environmentRevision <= 0L || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("frame handoff identity and extent must be positive");
        }
        Objects.requireNonNull(camera, "camera");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(lightmap, "lightmap");
        Objects.requireNonNull(fog, "fog");
        Objects.requireNonNull(depthProjection, "depthProjection");
    }
}
