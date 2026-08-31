package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;

/** Byte range in one independently addressable resource content plane. */
public record SemanticContentSlice(SemanticResourceId resource, int plane, long offset, long length) {
    public SemanticContentSlice {
        Objects.requireNonNull(resource, "resource");
        if (plane < 0 || offset < 0L || length < 0L) {
            throw new IllegalArgumentException("Invalid resource content slice");
        }
        Math.addExact(offset, length);
    }
}
