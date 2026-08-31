package top.ceroxe.mcvulkanrt.semantic;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Complete byte layout for one vertex-buffer binding. */
public record VertexLayout(int stride, int stepRate, List<Attribute> attributes) {
    public VertexLayout {
        if (stride <= 0 || stepRate < 0) throw new IllegalArgumentException("Invalid vertex layout");
        attributes = List.copyOf(Objects.requireNonNull(attributes, "attributes"));
        if (attributes.isEmpty() || attributes.size() > 16) {
            throw new IllegalArgumentException("A vertex layout must contain between one and sixteen attributes");
        }
        Set<AttributeKey> keys = new HashSet<>();
        for (Attribute attribute : attributes) {
            Objects.requireNonNull(attribute, "attribute");
            if (attribute.offset() > stride - attribute.format().byteSize()) {
                throw new IllegalArgumentException("Vertex attribute exceeds its stride: " + attribute.name());
            }
            if (!keys.add(new AttributeKey(attribute.name(), attribute.column()))) {
                throw new IllegalArgumentException("Duplicate vertex attribute column: " + attribute.name());
            }
        }
    }

    public record Attribute(String name, int column, int offset, SemanticFormat format) {
        public Attribute {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(format, "format");
            if (name.isBlank() || column < 0 || offset < 0 || offset % format.byteAlignment() != 0
                    || format.aspect() != SemanticFormat.Aspect.COLOR) {
                throw new IllegalArgumentException("Invalid vertex attribute");
            }
        }
    }

    private record AttributeKey(String name, int column) {
    }
}
