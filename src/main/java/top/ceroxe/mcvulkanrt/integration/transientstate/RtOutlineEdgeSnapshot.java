package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold copy of one final camera-relative outline segment. */
public record RtOutlineEdgeSnapshot(
        float x0, float y0, float z0,
        float x1, float y1, float z1,
        int color,
        float width,
        RtOutlineRenderStyle style,
        boolean afterTerrain
) {
}
