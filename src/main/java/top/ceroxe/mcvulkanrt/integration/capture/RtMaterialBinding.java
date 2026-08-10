package top.ceroxe.mcvulkanrt.integration.capture;

/** Neutral material binding; it intentionally carries no Minecraft model or BlockState. */
public record RtMaterialBinding(
        long materialId,
        long textureId,
        int blendMode,
        float alphaCutoff
) {
    public RtMaterialBinding {
        if (materialId == 0L || textureId == 0L) {
            throw new IllegalArgumentException("material and texture identities must be non-zero");
        }
        if (blendMode < 0 || blendMode > 3) {
            throw new IllegalArgumentException("blendMode is outside the neutral material range");
        }
        if (!Float.isFinite(alphaCutoff) || alphaCutoff < 0.0F || alphaCutoff > 1.0F) {
            throw new IllegalArgumentException("alphaCutoff must be finite and within [0, 1]");
        }
    }
}
