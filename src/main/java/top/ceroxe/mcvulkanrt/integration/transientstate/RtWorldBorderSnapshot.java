package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Exact frame-local world-border planes and appearance. */
public record RtWorldBorderSnapshot(
        double minX,
        double maxX,
        double minZ,
        double maxZ,
        int tint,
        double alpha,
        double renderDistance,
        float depthFar,
        float textureOffset
) {
    public RtWorldBorderSnapshot {
        if (!Double.isFinite(minX) || !Double.isFinite(maxX)
                || !Double.isFinite(minZ) || !Double.isFinite(maxZ)
                || !Double.isFinite(alpha) || minX > maxX || minZ > maxZ
                || !Double.isFinite(renderDistance) || renderDistance <= 0.0D
                || !Float.isFinite(depthFar) || depthFar <= 0.0F
                || !Float.isFinite(textureOffset)
                || alpha <= 0.0D || alpha > 1.0D) {
            throw new IllegalArgumentException("invalid world-border payload");
        }
    }
}
