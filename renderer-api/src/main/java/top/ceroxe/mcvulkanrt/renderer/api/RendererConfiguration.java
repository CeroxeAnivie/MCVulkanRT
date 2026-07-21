package top.ceroxe.mcvulkanrt.renderer.api;

/** Renderer-owned policy that must remain stable for one renderer lifetime. */
public record RendererConfiguration(
        int maxFramesInFlight,
        boolean validationEnabled,
        boolean gpuTimingsEnabled
) {
    public static final int DEFAULT_MAX_FRAMES_IN_FLIGHT = 3;

    public RendererConfiguration {
        if (maxFramesInFlight < 2 || maxFramesInFlight > 16) {
            throw new IllegalArgumentException("maxFramesInFlight must be in [2, 16]");
        }
    }

    public static RendererConfiguration defaults() {
        return new RendererConfiguration(DEFAULT_MAX_FRAMES_IN_FLIGHT, false, true);
    }
}
