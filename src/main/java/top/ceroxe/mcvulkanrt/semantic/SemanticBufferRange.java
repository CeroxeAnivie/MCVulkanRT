package top.ceroxe.mcvulkanrt.semantic;

/** Exact buffer subresource consumed by one semantic command and its generation. */
public record SemanticBufferRange(long bufferId, long offset, long length, long generation) {
    public SemanticBufferRange(long bufferId, long offset, long length) {
        this(bufferId, offset, length, 0L);
    }

    public SemanticBufferRange {
        if (bufferId < 0L || offset < 0L || length < 0L || generation < 0L) {
            throw new IllegalArgumentException("invalid semantic buffer range");
        }
    }

    public long stableHash() {
        long value = bufferId * 0x9E3779B97F4A7C15L + offset;
        value ^= length + 0xBF58476D1CE4E5B9L;
        value ^= generation * 0x94D049BB133111EBL;
        value ^= value >>> 29;
        return value;
    }
}
