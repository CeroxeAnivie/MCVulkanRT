package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;

/** Exact two-dimensional region of one texture mip and layer. */
public record SemanticTextureRegion(SemanticResourceId texture, int mipLevel, int layer,
        int x, int y, int width, int height) {
    public SemanticTextureRegion {
        Objects.requireNonNull(texture, "texture");
        if (mipLevel < 0 || layer < 0 || x < 0 || y < 0 || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid texture region");
        }
        Math.addExact(x, width);
        Math.addExact(y, height);
    }
}
