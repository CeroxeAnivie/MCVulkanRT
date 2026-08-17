package top.ceroxe.mcvulkanrt.semantic;

/** Stable process-local identity for one rendering resource. */
public record SemanticResourceId(long value) {
    public SemanticResourceId {
        if (value <= 0L) {
            throw new IllegalArgumentException("Resource identifiers must be positive");
        }
    }
}
