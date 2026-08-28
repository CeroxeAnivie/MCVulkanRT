package top.ceroxe.mcvulkanrt.semantic;

/** Exact clear values paired with one render-pass descriptor. */
public record SemanticRenderPassClearValues(float[] colorRgba, double depth, boolean depthPresent) {
    public SemanticRenderPassClearValues {
        colorRgba = colorRgba == null ? new float[0] : colorRgba.clone();
        if ((colorRgba.length & 3) != 0 || !Double.isFinite(depth)) {
            throw new IllegalArgumentException("invalid render-pass clear values");
        }
        for (float value : colorRgba) if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("non-finite color clear value");
        }
    }

    @Override public float[] colorRgba() { return colorRgba.clone(); }

    public boolean complete(int colorAttachmentCount, boolean hasDepth) {
        return colorRgba.length == colorAttachmentCount * 4
                // A depth attachment using LOAD has no clear value. The
                // render-pass load op is the authority for whether this
                // optional value is consumed; do not reject a legal LOAD.
                && (!depthPresent || depth >= 0.0 && depth <= 1.0);
    }

    public long stableHash() {
        long value = Double.doubleToRawLongBits(depth) ^ (depthPresent ? 1L : 0L);
        for (float component : colorRgba) value = Long.rotateLeft(value ^ Float.floatToRawIntBits(component), 7);
        return value;
    }
}
