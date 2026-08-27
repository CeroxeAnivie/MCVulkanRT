package top.ceroxe.mcvulkanrt.semantic;

/** A backing-buffer uniform declaration awaiting its real dynamic slice. */
public record SemanticDeferredUniform(long bufferId, long length, long generation) {
    public SemanticDeferredUniform {
        if (bufferId <= 0L || length <= 0L || generation < 0L) {
            throw new IllegalArgumentException("invalid deferred uniform fact");
        }
    }

    public long stableHash() {
        return bufferId * 0x9E3779B97F4A7C15L ^ length * 0xBF58476D1CE4E5B9L
                ^ generation * 0x94D049BB133111EBL;
    }
}
