package top.ceroxe.mcvulkanrt;

/** The client-wide RT switch, also read by the individual rendering paths. */
public final class RenderControl {
    private RenderControl() {}

    public static boolean disabled() {
        return !RenderSettings.RT.enabled();
    }
}
