package top.ceroxe.mcvulkanrt.renderer.api;

/** One render request against an explicitly bounded persistent-scene revision. */
public record RenderFrameRequest(
        long sequence,
        long requiredSceneRevision,
        int width,
        int height,
        CameraState camera,
        EnvironmentState environment
) {
    public RenderFrameRequest {
        if (sequence < 0L || requiredSceneRevision < 0L) {
            throw new IllegalArgumentException("frame and scene revisions must not be negative");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("frame extent must be positive");
        }
        long pixels = (long) width * height;
        if (pixels > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("frame extent exceeds supported pixel address space");
        }
        camera = java.util.Objects.requireNonNull(camera, "camera");
        environment = java.util.Objects.requireNonNull(environment, "environment");
    }
}
