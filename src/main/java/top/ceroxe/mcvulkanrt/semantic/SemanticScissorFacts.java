package top.ceroxe.mcvulkanrt.semantic;

/** Structured scissor state captured at a render-pass command boundary. */
public record SemanticScissorFacts(boolean enabled, int x, int y, int width, int height) {
    public boolean complete() {
        return width >= 0 && height >= 0 && (!enabled || width > 0 && height > 0);
    }

    public long stableHash() {
        long value = (enabled ? 1L : 0L) ^ x ^ ((long)y << 16)
                ^ ((long)width << 32) ^ ((long)height << 48);
        return value ^ (value >>> 29);
    }
}
