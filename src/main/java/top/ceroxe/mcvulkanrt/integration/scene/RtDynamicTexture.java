package top.ceroxe.mcvulkanrt.integration.scene;

/** Backend-neutral identity for one resolved texture revision. It owns no GPU handle. */
public record RtDynamicTexture(long textureId, long revision, long contentFingerprint) {
    public RtDynamicTexture {
        if (textureId == 0L) throw new IllegalArgumentException("texture identity must be non-zero");
        if (revision < 0L) throw new IllegalArgumentException("texture revision must be non-negative");
    }
}
