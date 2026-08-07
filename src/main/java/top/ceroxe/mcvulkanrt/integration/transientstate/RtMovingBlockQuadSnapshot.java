package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold copy of one exact vanilla final moving-block quad. */
public record RtMovingBlockQuadSnapshot(
        float[] positions,
        float[] normal,
        float[] uvs,
        int[] colors,
        int[] lights,
        int spriteId,
        int layer,
        int direction,
        int overlay
) {
    public RtMovingBlockQuadSnapshot {
        positions = positions.clone();
        normal = normal.clone();
        uvs = uvs.clone();
        colors = colors.clone();
        lights = lights.clone();
    }

    @Override public float[] positions() { return positions.clone(); }
    @Override public float[] normal() { return normal.clone(); }
    @Override public float[] uvs() { return uvs.clone(); }
    @Override public int[] colors() { return colors.clone(); }
    @Override public int[] lights() { return lights.clone(); }
}
