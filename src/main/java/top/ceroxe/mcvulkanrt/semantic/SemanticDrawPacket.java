package top.ceroxe.mcvulkanrt.semantic;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable capture of one physical draw.  The callback-backed {@link SemanticDrawState} is
 * intentionally reduced here while it is readable; no downstream consumer needs to reconstruct
 * binding state from names, object identity, or a later backend query.
 */
public record SemanticDrawPacket(PipelineState pipeline, List<VertexBinding> vertexBindings,
        IndexBinding indexBinding, List<UniformBinding> uniforms, List<TextureBinding> textures,
        ScissorState scissor, int baseVertex, int firstElement, int elementCount, int instanceCount,
        int firstInstance, boolean indexed, SemanticDrawState.IndexEncoding indexEncoding) {
    public SemanticDrawPacket {
        pipeline = Objects.requireNonNull(pipeline, "pipeline");
        vertexBindings = List.copyOf(Objects.requireNonNull(vertexBindings, "vertexBindings"));
        uniforms = List.copyOf(Objects.requireNonNull(uniforms, "uniforms"));
        textures = List.copyOf(Objects.requireNonNull(textures, "textures"));
        scissor = Objects.requireNonNull(scissor, "scissor");
        if (firstElement < 0 || elementCount < 0 || instanceCount <= 0 || firstInstance < 0
                || indexed != (indexEncoding != null)
                || indexBinding != null && (indexBinding.encoding() == null
                        || indexed && indexBinding.encoding() != indexEncoding)
                || indexed && indexBinding == null) {
            throw new IllegalArgumentException("invalid semantic draw packet");
        }
        vertexBindings.forEach(Objects::requireNonNull);
        uniforms.forEach(Objects::requireNonNull);
        textures.forEach(Objects::requireNonNull);
    }

    /** Copies every callback-visible field before the source draw callback returns. */
    public static SemanticDrawPacket capture(SemanticDrawState state, int baseVertex, int firstElement,
            int elementCount, int instanceCount, int firstInstance, boolean indexed,
            SemanticDrawState.IndexEncoding indexEncoding) {
        Objects.requireNonNull(state, "state");
        ArrayList<VertexBinding> vertices = new ArrayList<>(state.vertexBufferCount());
        for (int index = 0; index < state.vertexBufferCount(); ++index) {
            vertices.add(new VertexBinding(state.vertexBufferSlot(index), state.vertexBufferResource(index),
                    state.vertexBufferOffset(index), state.vertexBufferLength(index)));
        }
        ArrayList<UniformBinding> uniforms = new ArrayList<>(state.uniformCount());
        for (int index = 0; index < state.uniformCount(); ++index) {
            uniforms.add(new UniformBinding(state.uniformName(index), state.uniformResource(index),
                    state.uniformOffset(index), state.uniformLength(index), state.uniformDynamic(index),
                    state.uniformArrayElement(index)));
        }
        ArrayList<TextureBinding> textures = new ArrayList<>(state.textureCount());
        for (int index = 0; index < state.textureCount(); ++index) {
            textures.add(new TextureBinding(state.textureName(index), state.textureView(index), state.sampler(index),
                    state.textureArrayElement(index)));
        }
        IndexBinding indexBinding = state.indexBuffer() == null ? null
                : new IndexBinding(state.indexBuffer(), Objects.requireNonNull(state.indexEncoding(), "indexEncoding"));
        return new SemanticDrawPacket(state.pipeline(), vertices, indexBinding, uniforms, textures,
                new ScissorState(state.scissorEnabled(), state.scissorX(), state.scissorY(),
                        state.scissorWidth(), state.scissorHeight()), baseVertex, firstElement, elementCount,
                instanceCount, firstInstance, indexed, indexEncoding);
    }

    /**
     * Converts the coordinator's compact immutable world fact only when a consumer actually
     * replays an ordinary package.  The render-thread recorder can therefore retain ordering
     * without allocating the nested packet graph for every draw.
     */
    public static SemanticDrawPacket fromWorldDraw(SemanticWorldFrame.Draw source) {
        Objects.requireNonNull(source, "source");
        ArrayList<VertexBinding> vertices = new ArrayList<>(source.vertexBuffers().size());
        for (SemanticWorldFrame.BufferBinding binding : source.vertexBuffers()) {
            vertices.add(new VertexBinding(binding.slot(), binding.resource(), binding.offset(), binding.length()));
        }
        ArrayList<UniformBinding> uniforms = new ArrayList<>(source.uniforms().size());
        for (SemanticWorldFrame.UniformBinding binding : source.uniforms()) {
            uniforms.add(new UniformBinding(binding.name(), binding.resource(), binding.offset(), binding.length(),
                    binding.dynamic(), binding.arrayElement()));
        }
        ArrayList<TextureBinding> textures = new ArrayList<>(source.textures().size());
        for (SemanticWorldFrame.TextureBinding binding : source.textures()) {
            textures.add(new TextureBinding(binding.name(), binding.textureView(), binding.sampler(),
                    binding.arrayElement()));
        }
        IndexBinding index = source.indexBuffer() == null ? null
                : new IndexBinding(source.indexBuffer(), Objects.requireNonNull(source.indexEncoding(), "indexEncoding"));
        return new SemanticDrawPacket(source.pipeline(), vertices, index, uniforms, textures,
                new ScissorState(source.scissorEnabled(), source.scissorX(), source.scissorY(),
                        source.scissorWidth(), source.scissorHeight()), source.baseVertex(), source.firstElement(),
                source.elementCount(), source.instanceCount(), source.firstInstance(), source.indexed(),
                source.indexEncoding());
    }

    /**
     * Rehydrates the callback-facing state contract without exposing any source callback object.
     * This is used only when a sealed package is deliberately replayed into a backend projector;
     * all values come from this immutable packet and therefore cannot observe a later draw.
     */
    public SemanticDrawState stateView() {
        SemanticDrawPacket packet = this;
        return new SemanticDrawState() {
            @Override public PipelineState pipeline() { return packet.pipeline(); }
            @Override public int vertexBufferCount() { return packet.vertexBindings().size(); }
            @Override public int vertexBufferSlot(int index) { return packet.vertexBindings().get(index).slot(); }
            @Override public SemanticResourceId vertexBufferResource(int index) {
                return packet.vertexBindings().get(index).resource();
            }
            @Override public long vertexBufferOffset(int index) { return packet.vertexBindings().get(index).offset(); }
            @Override public long vertexBufferLength(int index) { return packet.vertexBindings().get(index).length(); }
            @Override public SemanticResourceId indexBuffer() {
                return packet.indexBinding() == null ? null : packet.indexBinding().resource();
            }
            @Override public IndexEncoding indexEncoding() {
                return packet.indexBinding() == null ? null : packet.indexBinding().encoding();
            }
            @Override public int uniformCount() { return packet.uniforms().size(); }
            @Override public String uniformName(int index) { return packet.uniforms().get(index).name(); }
            @Override public SemanticResourceId uniformResource(int index) {
                return packet.uniforms().get(index).resource();
            }
            @Override public long uniformOffset(int index) { return packet.uniforms().get(index).offset(); }
            @Override public long uniformLength(int index) { return packet.uniforms().get(index).length(); }
            @Override public boolean uniformDynamic(int index) { return packet.uniforms().get(index).dynamic(); }
            @Override public int uniformArrayElement(int index) { return packet.uniforms().get(index).arrayElement(); }
            @Override public int textureCount() { return packet.textures().size(); }
            @Override public String textureName(int index) { return packet.textures().get(index).name(); }
            @Override public SemanticResourceId textureView(int index) {
                return packet.textures().get(index).textureView();
            }
            @Override public SemanticResourceId sampler(int index) { return packet.textures().get(index).sampler(); }
            @Override public int textureArrayElement(int index) { return packet.textures().get(index).arrayElement(); }
            @Override public boolean scissorEnabled() { return packet.scissor().enabled(); }
            @Override public int scissorX() { return packet.scissor().x(); }
            @Override public int scissorY() { return packet.scissor().y(); }
            @Override public int scissorWidth() { return packet.scissor().width(); }
            @Override public int scissorHeight() { return packet.scissor().height(); }
        };
    }

    public record VertexBinding(int slot, SemanticResourceId resource, long offset, long length) {
        public VertexBinding {
            Objects.requireNonNull(resource, "resource");
            if (slot < 0 || slot >= 16 || offset < 0L || length <= 0L) {
                throw new IllegalArgumentException("invalid semantic vertex binding");
            }
            Math.addExact(offset, length);
        }
    }

    public record IndexBinding(SemanticResourceId resource, SemanticDrawState.IndexEncoding encoding) {
        public IndexBinding {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(encoding, "encoding");
        }
    }

    public record UniformBinding(String name, SemanticResourceId resource, long offset, long length,
            boolean dynamic, int arrayElement) {
        public UniformBinding {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(resource, "resource");
            if (name.isBlank() || offset < 0L || length <= 0L || arrayElement < -1) {
                throw new IllegalArgumentException("invalid semantic uniform binding");
            }
            Math.addExact(offset, length);
        }
    }

    public record TextureBinding(String name, SemanticResourceId textureView, SemanticResourceId sampler,
            int arrayElement) {
        public TextureBinding {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(textureView, "textureView");
            Objects.requireNonNull(sampler, "sampler");
            if (name.isBlank() || arrayElement < -1) throw new IllegalArgumentException("invalid semantic texture binding");
        }
    }

    public record ScissorState(boolean enabled, int x, int y, int width, int height) {
        public ScissorState {
            if (enabled && (x < 0 || y < 0 || width < 0 || height < 0)) {
                throw new IllegalArgumentException("invalid semantic scissor state");
            }
        }
    }
}
