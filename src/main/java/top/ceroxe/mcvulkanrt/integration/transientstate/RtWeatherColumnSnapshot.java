package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold-boundary copy of one rain or snow column. */
public record RtWeatherColumnSnapshot(
        boolean snow,
        int x,
        int z,
        int bottomY,
        int topY,
        float uOffset,
        float vOffset,
        int packedLight,
        float intensity,
        int radius
) {
}
