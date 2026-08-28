package top.ceroxe.mcvulkanrt.semantic;

/** Complete immutable vertex element fact copied from the source format descriptor. */
public record SemanticVertexAttribute(String name, int offset, String format) {
    public SemanticVertexAttribute {
        if (name == null || name.isBlank() || offset < 0 || format == null || format.isBlank()) {
            throw new IllegalArgumentException("invalid semantic vertex attribute");
        }
    }

    public long stableHash() {
        long value = name.hashCode() ^ format.hashCode() ^ offset;
        return value ^ (value >>> 29);
    }
}
