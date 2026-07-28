package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Cold copy of one leash curve authority payload. */
public record RtLeashPayloadSnapshot(
        float[] transform,
        double offsetX, double offsetY, double offsetZ,
        double startX, double startY, double startZ,
        double endX, double endY, double endZ,
        int startBlockLight, int endBlockLight, int startSkyLight, int endSkyLight,
        boolean slack
) {
    public RtLeashPayloadSnapshot { transform = transform.clone(); }
    @Override public float[] transform() { return transform.clone(); }
}
