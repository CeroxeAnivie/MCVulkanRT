package top.ceroxe.mcvulkanrt.semantic;

/**
 * One bounded resident rectangle of a texture subresource.  A texture may be
 * sparse (for example a glyph atlas allocated with an uninitialised backing
 * store); the replay oracle must prove that each draw's sampled footprint is
 * contained in these rectangles before accepting the package.
 */
public record SemanticTextureCoverage(int mip, int layer, int x, int y, int width, int height) {
    public SemanticTextureCoverage {
        if (mip < 0 || layer < 0 || x < 0 || y < 0 || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("texture coverage rectangle is invalid");
        }
    }

    public boolean contains(int requiredX, int requiredY, int requiredWidth, int requiredHeight) {
        if (requiredX < x || requiredY < y || requiredWidth < 0 || requiredHeight < 0) return false;
        try {
            return Math.addExact(requiredX, requiredWidth) <= Math.addExact(x, width)
                    && Math.addExact(requiredY, requiredHeight) <= Math.addExact(y, height);
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    public long stableHash() {
        long value = mip * 0x9E3779B97F4A7C15L ^ layer;
        value = Long.rotateLeft(value ^ x, 11);
        value = Long.rotateLeft(value ^ y, 13);
        value = Long.rotateLeft(value ^ width, 17);
        return Long.rotateLeft(value ^ height, 19);
    }
}
