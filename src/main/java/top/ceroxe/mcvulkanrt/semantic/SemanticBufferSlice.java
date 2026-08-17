package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;

/** Typed buffer binding range used by vertex, index, uniform, and copy commands. */
public record SemanticBufferSlice(SemanticResourceId buffer, long offset, long length) {
    public SemanticBufferSlice {
        Objects.requireNonNull(buffer, "buffer");
        if (offset < 0L || length < 0L) throw new IllegalArgumentException("Invalid buffer slice");
        Math.addExact(offset, length);
    }

    public SemanticContentSlice content() {
        return new SemanticContentSlice(buffer, 0, offset, length);
    }
}
