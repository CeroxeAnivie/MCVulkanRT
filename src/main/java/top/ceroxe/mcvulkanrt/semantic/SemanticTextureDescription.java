package top.ceroxe.mcvulkanrt.semantic;

/** Complete bounded texture allocation facts captured from the source API. */
public record SemanticTextureDescription(int usage, String format, int blockSize, int width, int height,
        int depthOrLayers, int mipLevels, int sampleCount, String dimension, String aspect) {
    public boolean complete() {
        return format != null && !format.isBlank() && blockSize > 0 && width > 0 && height > 0
                && depthOrLayers > 0 && mipLevels > 0 && sampleCount > 0
                && dimension != null && !dimension.isBlank() && aspect != null && !aspect.isBlank()
                && (aspect.equals("COLOR") || aspect.equals("DEPTH") || aspect.equals("STENCIL")
                    || aspect.equals("DEPTH_STENCIL"));
    }

    public long stableHash() {
        long value = usage ^ format.hashCode() ^ blockSize ^ width ^ ((long)height << 16)
                ^ ((long)depthOrLayers << 32) ^ ((long)mipLevels << 7) ^ ((long)sampleCount << 13)
                ^ dimension.hashCode() ^ aspect.hashCode();
        return value ^ (value >>> 29);
    }
}
