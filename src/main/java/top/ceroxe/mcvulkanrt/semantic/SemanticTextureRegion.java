package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;

/** Exact two-dimensional region spanning contiguous layers of one texture mip. */
public record SemanticTextureRegion(SemanticResourceId texture, int mipLevel, int layer, int layerCount,
        int x, int y, int width, int height) {
    public SemanticTextureRegion {
        Objects.requireNonNull(texture, "texture");
        if (mipLevel < 0 || layer < 0 || layerCount <= 0 || x < 0 || y < 0 || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid texture region");
        }
        Math.addExact(layer, layerCount);
        Math.addExact(x, width);
        Math.addExact(y, height);
    }

    /** Compatibility constructor for transfers that address exactly one layer. */
    public SemanticTextureRegion(SemanticResourceId texture, int mipLevel, int layer,
            int x, int y, int width, int height) {
        this(texture, mipLevel, layer, 1, x, y, width, height);
    }
}
