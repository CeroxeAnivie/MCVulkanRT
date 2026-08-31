package top.ceroxe.mcvulkanrt.semantic;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable world, resource, camera, and draw facts for one semantic frame interval. */
public record SemanticWorldFrame(long sequence, int width, int height, SemanticViewState view,
        boolean complete, String rejection, List<Draw> draws,
        Map<SemanticResourceId, ResourceFact> resources, long structureSignature, long submissions) {
    public SemanticWorldFrame(long sequence, int width, int height, SemanticViewState view,
            boolean complete, String rejection, List<Draw> draws,
            Map<SemanticResourceId, ResourceFact> resources, long submissions) {
        this(sequence, width, height, view, complete, rejection, draws, resources,
                structuralSignature(draws), submissions);
    }

    public SemanticWorldFrame {
        if (sequence < 0L || width <= 0 || height <= 0 || submissions < 0L) {
            throw new IllegalArgumentException("invalid semantic world frame metadata");
        }
        if (view == null && complete) throw new IllegalArgumentException("complete frame has no camera view");
        if (complete == (rejection != null)) {
            throw new IllegalArgumentException("complete frame and rejection must be mutually exclusive");
        }
        Objects.requireNonNull(draws, "draws");
        draws = draws instanceof ImmutableDrawList ? draws : List.copyOf(draws);
        resources = Map.copyOf(Objects.requireNonNull(resources, "resources"));
    }

    public static long structuralSignature(List<Draw> draws) {
        Objects.requireNonNull(draws, "draws");
        long value = 0xcbf29ce484222325L;
        for (Draw draw : draws) value = mix(value, draw.hashCode());
        return mix(value, draws.size());
    }

    private static long mix(long value, long component) {
        return (value ^ component) * 0x100000001b3L;
    }

    /** Marker for a list whose owner has already frozen all backing arrays. */
    public interface ImmutableDrawList extends List<Draw> {
        /**
         * Primitive ownership facts captured alongside the flat draw arrays.  Ordinary sealing
         * consumes these facts directly instead of materializing every lazy Draw record just to
         * rediscover the same input ranges.
         */
        default InputCoverage inputCoverage() {
            return InputCoverage.empty();
        }

        default boolean hasInputCoverage() {
            return false;
        }
    }

    /**
     * Backend-neutral CPU input ranges captured for the frame's draw transaction.  Buffer ranges
     * are already deduplicated by identity and exact byte interval; texture views remain views so
     * the package seal can expand them against the frame's immutable resource descriptors.
     */
    public record InputCoverage(List<SemanticContentSlice> bufferRanges,
            List<SemanticResourceId> textureViews) {
        public InputCoverage {
            bufferRanges = List.copyOf(Objects.requireNonNull(bufferRanges, "bufferRanges"));
            textureViews = List.copyOf(Objects.requireNonNull(textureViews, "textureViews"));
            bufferRanges.forEach(Objects::requireNonNull);
            textureViews.forEach(Objects::requireNonNull);
        }

        public static InputCoverage empty() {
            return new InputCoverage(List.of(), List.of());
        }

        public boolean isEmpty() {
            return bufferRanges.isEmpty() && textureViews.isEmpty();
        }
    }

    public record ResourceFact(SemanticResourceId id, SemanticResourceDescriptor descriptor,
            long contentVersion) {
        public ResourceFact {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(descriptor, "descriptor");
            if (contentVersion < -1L) throw new IllegalArgumentException("contentVersion must be at least -1");
        }
    }

    public record Draw(PipelineState pipeline, List<BufferBinding> vertexBuffers,
            SemanticResourceId indexBuffer, SemanticDrawState.IndexEncoding indexEncoding,
            List<UniformBinding> uniforms, List<TextureBinding> textures, boolean scissorEnabled,
            int scissorX, int scissorY, int scissorWidth, int scissorHeight, int baseVertex,
            int firstElement, int elementCount, int instanceCount, int firstInstance, boolean indexed,
            long indexOffset, long indexLength) {
        public Draw(PipelineState pipeline, List<BufferBinding> vertexBuffers,
                SemanticResourceId indexBuffer, SemanticDrawState.IndexEncoding indexEncoding,
                List<UniformBinding> uniforms, List<TextureBinding> textures, boolean scissorEnabled,
                int scissorX, int scissorY, int scissorWidth, int scissorHeight, int baseVertex,
                int firstElement, int elementCount, int instanceCount, int firstInstance, boolean indexed) {
            this(pipeline, vertexBuffers, indexBuffer, indexEncoding, uniforms, textures, scissorEnabled,
                    scissorX, scissorY, scissorWidth, scissorHeight, baseVertex, firstElement, elementCount,
                    instanceCount, firstInstance, indexed, indexed ? -1L : 0L, indexed ? -1L : 0L);
        }

        public Draw {
            pipeline = Objects.requireNonNull(pipeline, "pipeline");
            vertexBuffers = List.copyOf(Objects.requireNonNull(vertexBuffers, "vertexBuffers"));
            uniforms = List.copyOf(Objects.requireNonNull(uniforms, "uniforms"));
            textures = List.copyOf(Objects.requireNonNull(textures, "textures"));
            if (indexed != (indexEncoding != null)) throw new IllegalArgumentException("draw index mode mismatch");
            if (indexed && (indexBuffer == null || indexOffset < 0L || indexLength <= 0L)) {
                throw new IllegalArgumentException("indexed draw requires an exact index range");
            }
            if (!indexed && (indexOffset != 0L || indexLength != 0L)) {
                throw new IllegalArgumentException("non-indexed draw must not carry an index range");
            }
        }

        public static Draw capture(SemanticDrawState source, int baseVertex, int firstElement,
                int elementCount, int instanceCount, int firstInstance, boolean indexed,
                SemanticDrawState.IndexEncoding encoding) {
            Objects.requireNonNull(source, "state");
            ArrayList<BufferBinding> vertices = new ArrayList<>(source.vertexBufferCount());
            for (int i = 0; i < source.vertexBufferCount(); i++) {
                vertices.add(new BufferBinding(source.vertexBufferSlot(i), source.vertexBufferResource(i),
                        source.vertexBufferOffset(i), source.vertexBufferLength(i)));
            }
            ArrayList<UniformBinding> uniforms = new ArrayList<>(source.uniformCount());
            for (int i = 0; i < source.uniformCount(); i++) {
                uniforms.add(new UniformBinding(source.uniformName(i), source.uniformResource(i),
                        source.uniformOffset(i), source.uniformLength(i), source.uniformDynamic(i),
                        source.uniformArrayElement(i)));
            }
            ArrayList<TextureBinding> textures = new ArrayList<>(source.textureCount());
            for (int i = 0; i < source.textureCount(); i++) {
                textures.add(new TextureBinding(source.textureName(i), source.textureView(i), source.sampler(i),
                        source.textureArrayElement(i)));
            }
            return new Draw(source.pipeline(), vertices, source.indexBuffer(), encoding, uniforms, textures,
                    source.scissorEnabled(), source.scissorX(), source.scissorY(), source.scissorWidth(),
                    source.scissorHeight(), baseVertex, firstElement, elementCount, instanceCount, firstInstance,
                    indexed, indexed ? source.indexBufferOffset() : 0L,
                    indexed ? source.indexBufferLength() : 0L);
        }
    }

    public record BufferBinding(int slot, SemanticResourceId resource, long offset, long length) {
        public BufferBinding {
            if (slot < 0 || slot >= 16 || offset < 0L || length <= 0L) {
                throw new IllegalArgumentException("invalid captured vertex buffer binding");
            }
            Objects.requireNonNull(resource, "resource");
            Math.addExact(offset, length);
        }
    }

    public record UniformBinding(String name, SemanticResourceId resource, long offset, long length,
            boolean dynamic, int arrayElement) {
        public UniformBinding {
            if (name == null || name.isBlank() || offset < 0L || length <= 0L || arrayElement < -1) {
                throw new IllegalArgumentException("invalid captured uniform binding");
            }
            Objects.requireNonNull(resource, "resource");
            Math.addExact(offset, length);
        }
    }

    public record TextureBinding(String name, SemanticResourceId textureView, SemanticResourceId sampler,
            int arrayElement) {
        public TextureBinding {
            if (name == null || name.isBlank() || arrayElement < -1) {
                throw new IllegalArgumentException("invalid captured texture name");
            }
            Objects.requireNonNull(textureView, "textureView");
            Objects.requireNonNull(sampler, "sampler");
        }
    }
}
