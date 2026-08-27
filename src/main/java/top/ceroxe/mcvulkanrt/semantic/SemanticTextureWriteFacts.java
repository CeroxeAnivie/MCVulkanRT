package top.ceroxe.mcvulkanrt.semantic;

/** Structured destination rectangle for a texture upload. */
public record SemanticTextureWriteFacts(int x, int y, int width, int height,
        int textureWidth, int textureHeight, int depthOrLayers, int mipLevels, int blockSize) {
    public boolean complete() {
        return x >= 0 && y >= 0 && width > 0 && height > 0
                && textureWidth > 0 && textureHeight > 0 && depthOrLayers > 0
                && mipLevels > 0 && blockSize > 0;
    }

    public long stableHash() {
        long value = x ^ ((long)y << 16) ^ ((long)width << 32) ^ ((long)height << 48)
                ^ ((long)textureWidth << 7) ^ ((long)textureHeight << 19)
                ^ ((long)depthOrLayers << 31) ^ ((long)mipLevels << 43) ^ blockSize;
        return value ^ (value >>> 29);
    }
}
