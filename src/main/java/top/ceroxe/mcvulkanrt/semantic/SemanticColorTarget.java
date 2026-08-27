package top.ceroxe.mcvulkanrt.semantic;

/** Platform-neutral color target state captured from the linked pipeline. */
public record SemanticColorTarget(String format, int writeMask, String blend) {
    public boolean complete() {
        return format != null && !format.isBlank() && writeMask >= 0 && writeMask <= 15
                && blend != null && !blend.isBlank();
    }

    public long stableHash() {
        long value = format.hashCode() ^ ((long) writeMask << 32) ^ blend.hashCode();
        return value ^ (value >>> 29);
    }
}
