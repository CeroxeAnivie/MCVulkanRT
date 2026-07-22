package top.ceroxe.mcvulkanrt.bridge.runtime;

import top.ceroxe.mcvulkanrt.renderer.api.CameraState;
import top.ceroxe.mcvulkanrt.renderer.api.EnvironmentState;
import top.ceroxe.mcvulkanrt.renderer.api.LightmapState;
import top.ceroxe.mcvulkanrt.renderer.api.RenderFrameRequest;

import java.util.Objects;

/** Immutable frame-local facts extracted from Minecraft before renderer submission. */
public record FrameFacts(
        int width,
        int height,
        CameraState camera,
        EnvironmentState environment,
        LightmapState lightmap
) {
    public FrameFacts(int width, int height, CameraState camera, EnvironmentState environment) {
        this(width, height, camera, environment, LightmapState.fullIntensity());
    }

    public FrameFacts {
        if (width <= 0 || height <= 0 || (long) width * height > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("frame extent must fit the renderer pixel address space");
        }
        camera = Objects.requireNonNull(camera, "camera");
        environment = Objects.requireNonNull(environment, "environment");
        lightmap = Objects.requireNonNull(lightmap, "lightmap");
    }

    RenderFrameRequest toRequest(long sequence, long sceneRevision) {
        return new RenderFrameRequest(sequence, sceneRevision, width, height, camera, environment, lightmap);
    }
}
