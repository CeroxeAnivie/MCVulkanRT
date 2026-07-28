package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Exact frame-local world-border planes and appearance. */
public record RtWorldBorderSnapshot(
        double minX,
        double maxX,
        double minZ,
        double maxZ,
        int tint,
        double alpha
) {
    public RtWorldBorderSnapshot {
        if (!Double.isFinite(minX) || !Double.isFinite(maxX)
                || !Double.isFinite(minZ) || !Double.isFinite(maxZ)
                || !Double.isFinite(alpha) || minX > maxX || minZ > maxZ
                || alpha <= 0.0D || alpha > 1.0D) {
            throw new IllegalArgumentException("invalid world-border payload");
        }
    }
}
