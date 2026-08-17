package top.ceroxe.mcvulkanrt.semantic;

import java.util.Objects;

/** Fixed-capacity current bindings used only to cross-check replay callbacks. */
final class SemanticReplayBindingState {
    private static final int MAXIMUM_VERTEX_BINDINGS = 16;

    private final int maximumNamedBindings;
    private final SemanticResourceId[] vertexResources = new SemanticResourceId[MAXIMUM_VERTEX_BINDINGS];
    private final long[] vertexOffsets = new long[MAXIMUM_VERTEX_BINDINGS];
    private final long[] vertexLengths = new long[MAXIMUM_VERTEX_BINDINGS];
    private final String[] uniformNames;
    private final SemanticResourceId[] uniformResources;
    private final long[] uniformOffsets;
    private final long[] uniformLengths;
    private final boolean[] uniformDynamic;
    private final boolean[] dynamicHadPersistent;
    private final SemanticResourceId[] previousResources;
    private final long[] previousOffsets;
    private final long[] previousLengths;
    private final String[] textureNames;
    private final SemanticResourceId[] textureViews;
    private final SemanticResourceId[] samplers;
    private PipelineState pipeline;
    private SemanticResourceId indexResource;
    private SemanticDrawState.IndexEncoding indexEncoding;
    private int uniformCount;
    private int textureCount;
    private boolean scissorEnabled;
    private int scissorX;
    private int scissorY;
    private int scissorWidth;
    private int scissorHeight;

    SemanticReplayBindingState(int maximumNamedBindings) {
        if (maximumNamedBindings <= 0) throw new IllegalArgumentException("Named-binding capacity must be positive");
        this.maximumNamedBindings = maximumNamedBindings;
        uniformNames = new String[maximumNamedBindings];
        uniformResources = new SemanticResourceId[maximumNamedBindings];
        uniformOffsets = new long[maximumNamedBindings];
        uniformLengths = new long[maximumNamedBindings];
        uniformDynamic = new boolean[maximumNamedBindings];
        dynamicHadPersistent = new boolean[maximumNamedBindings];
        previousResources = new SemanticResourceId[maximumNamedBindings];
        previousOffsets = new long[maximumNamedBindings];
        previousLengths = new long[maximumNamedBindings];
        textureNames = new String[maximumNamedBindings];
        textureViews = new SemanticResourceId[maximumNamedBindings];
        samplers = new SemanticResourceId[maximumNamedBindings];
        clear();
    }

    void bindPipeline(PipelineState value) {
        pipeline = Objects.requireNonNull(value, "pipeline");
    }

    void bindVertex(int slot, SemanticResourceId resource, long offset, long length) {
        requireVertexSlot(slot);
        vertexResources[slot] = Objects.requireNonNull(resource, "vertex resource");
        vertexOffsets[slot] = offset;
        vertexLengths[slot] = length;
    }

    void unbindVertex(int slot) {
        requireVertexSlot(slot);
        vertexResources[slot] = null;
        vertexOffsets[slot] = 0L;
        vertexLengths[slot] = 0L;
    }

    void bindIndex(SemanticResourceId resource, SemanticDrawState.IndexEncoding encoding) {
        indexResource = Objects.requireNonNull(resource, "index resource");
        indexEncoding = Objects.requireNonNull(encoding, "index encoding");
    }

    void unbindIndex(SemanticDrawState.IndexEncoding encoding) {
        indexResource = null;
        indexEncoding = Objects.requireNonNull(encoding, "index encoding");
    }

    void bindUniform(String name, SemanticResourceId resource, long offset, long length) {
        int index = findOrAppend(name, uniformNames, uniformCount);
        if (index == uniformCount) {
            if (uniformCount == maximumNamedBindings) throw new IllegalStateException("Replay uniform capacity exceeded");
            uniformNames[index] = name;
            ++uniformCount;
        }
        uniformResources[index] = Objects.requireNonNull(resource, "uniform resource");
        uniformOffsets[index] = offset;
        uniformLengths[index] = length;
        clearDynamic(index);
    }

    void bindDynamicUniform(String name, SemanticResourceId resource, long offset, long length) {
        int index = findOrAppend(name, uniformNames, uniformCount);
        boolean persistent = index < uniformCount;
        if (!persistent) {
            if (uniformCount == maximumNamedBindings) throw new IllegalStateException("Replay uniform capacity exceeded");
            uniformNames[index] = name;
            ++uniformCount;
        }
        if (!uniformDynamic[index]) {
            uniformDynamic[index] = true;
            dynamicHadPersistent[index] = persistent;
            if (persistent) {
                previousResources[index] = uniformResources[index];
                previousOffsets[index] = uniformOffsets[index];
                previousLengths[index] = uniformLengths[index];
            }
        }
        uniformResources[index] = Objects.requireNonNull(resource, "dynamic uniform resource");
        uniformOffsets[index] = offset;
        uniformLengths[index] = length;
    }

    void bindTexture(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        int index = findOrAppend(name, textureNames, textureCount);
        if (index == textureCount) {
            if (textureCount == maximumNamedBindings) throw new IllegalStateException("Replay texture capacity exceeded");
            textureNames[index] = name;
            ++textureCount;
        }
        textureViews[index] = Objects.requireNonNull(textureView, "texture view");
        samplers[index] = Objects.requireNonNull(sampler, "sampler");
    }

    void unbindTexture(String name) {
        int index = find(name, textureNames, textureCount);
        if (index < 0) return;
        for (int cursor = index; cursor + 1 < textureCount; ++cursor) {
            textureNames[cursor] = textureNames[cursor + 1];
            textureViews[cursor] = textureViews[cursor + 1];
            samplers[cursor] = samplers[cursor + 1];
        }
        --textureCount;
        textureNames[textureCount] = null;
        textureViews[textureCount] = null;
        samplers[textureCount] = null;
    }

    void setScissor(boolean enabled, int x, int y, int width, int height) {
        scissorEnabled = enabled;
        scissorX = x;
        scissorY = y;
        scissorWidth = width;
        scissorHeight = height;
    }

    boolean matches(SemanticDrawState state) {
        if (!Objects.equals(pipeline, state.pipeline())) return false;
        int vertexCount = 0;
        for (SemanticResourceId resource : vertexResources) if (resource != null) ++vertexCount;
        if (vertexCount != state.vertexBufferCount()) return false;
        int stateIndex = 0;
        for (int slot = 0; slot < vertexResources.length; ++slot) {
            if (vertexResources[slot] == null) continue;
            if (state.vertexBufferSlot(stateIndex) != slot
                    || !vertexResources[slot].equals(state.vertexBufferResource(stateIndex))
                    || vertexOffsets[slot] != state.vertexBufferOffset(stateIndex)
                    || vertexLengths[slot] != state.vertexBufferLength(stateIndex)) return false;
            ++stateIndex;
        }
        if (!Objects.equals(indexResource, state.indexBuffer())) return false;
        if (indexResource != null && indexEncoding != state.indexEncoding()) return false;
        if (uniformCount != state.uniformCount()) return false;
        for (int index = 0; index < uniformCount; ++index) {
            if (!uniformNames[index].equals(state.uniformName(index))
                    || !uniformResources[index].equals(state.uniformResource(index))
                    || uniformOffsets[index] != state.uniformOffset(index)
                    || uniformLengths[index] != state.uniformLength(index)) return false;
        }
        if (textureCount != state.textureCount()) return false;
        for (int index = 0; index < textureCount; ++index) {
            if (!textureNames[index].equals(state.textureName(index))
                    || !textureViews[index].equals(state.textureView(index))
                    || !samplers[index].equals(state.sampler(index))) return false;
        }
        return scissorEnabled == state.scissorEnabled() && scissorX == state.scissorX()
                && scissorY == state.scissorY() && scissorWidth == state.scissorWidth()
                && scissorHeight == state.scissorHeight();
    }

    boolean references(SemanticResourceId id) {
        for (SemanticResourceId resource : vertexResources) if (id.equals(resource)) return true;
        if (id.equals(indexResource)) return true;
        for (int index = 0; index < uniformCount; ++index) {
            if (id.equals(uniformResources[index])
                    || uniformDynamic[index] && dynamicHadPersistent[index]
                            && id.equals(previousResources[index])) return true;
        }
        for (int index = 0; index < textureCount; ++index) {
            if (id.equals(textureViews[index]) || id.equals(samplers[index])) return true;
        }
        return false;
    }

    boolean hasDynamicUniforms() {
        for (int index = 0; index < uniformCount; ++index) if (uniformDynamic[index]) return true;
        return false;
    }

    void clearDynamicUniforms() {
        for (int index = uniformCount - 1; index >= 0; --index) {
            if (!uniformDynamic[index]) continue;
            if (dynamicHadPersistent[index]) {
                uniformResources[index] = previousResources[index];
                uniformOffsets[index] = previousOffsets[index];
                uniformLengths[index] = previousLengths[index];
                clearDynamic(index);
            } else {
                removeUniform(index);
            }
        }
    }

    void clear() {
        for (int slot = 0; slot < vertexResources.length; ++slot) {
            vertexResources[slot] = null;
            vertexOffsets[slot] = 0L;
            vertexLengths[slot] = 0L;
        }
        pipeline = null;
        indexResource = null;
        indexEncoding = null;
        for (int index = 0; index < uniformCount; ++index) clearUniform(index);
        uniformCount = 0;
        for (int index = 0; index < textureCount; ++index) {
            textureNames[index] = null;
            textureViews[index] = null;
            samplers[index] = null;
        }
        textureCount = 0;
        setScissor(false, 0, 0, 0, 0);
    }

    private void removeUniform(int index) {
        for (int cursor = index; cursor + 1 < uniformCount; ++cursor) {
            uniformNames[cursor] = uniformNames[cursor + 1];
            uniformResources[cursor] = uniformResources[cursor + 1];
            uniformOffsets[cursor] = uniformOffsets[cursor + 1];
            uniformLengths[cursor] = uniformLengths[cursor + 1];
            uniformDynamic[cursor] = uniformDynamic[cursor + 1];
            dynamicHadPersistent[cursor] = dynamicHadPersistent[cursor + 1];
            previousResources[cursor] = previousResources[cursor + 1];
            previousOffsets[cursor] = previousOffsets[cursor + 1];
            previousLengths[cursor] = previousLengths[cursor + 1];
        }
        --uniformCount;
        clearUniform(uniformCount);
    }

    private void clearUniform(int index) {
        uniformNames[index] = null;
        uniformResources[index] = null;
        uniformOffsets[index] = 0L;
        uniformLengths[index] = 0L;
        uniformDynamic[index] = false;
        dynamicHadPersistent[index] = false;
        previousResources[index] = null;
        previousOffsets[index] = 0L;
        previousLengths[index] = 0L;
    }

    private void clearDynamic(int index) {
        uniformDynamic[index] = false;
        dynamicHadPersistent[index] = false;
        previousResources[index] = null;
        previousOffsets[index] = 0L;
        previousLengths[index] = 0L;
    }

    private static int findOrAppend(String name, String[] names, int count) {
        Objects.requireNonNull(name, "binding name");
        int index = find(name, names, count);
        return index < 0 ? count : index;
    }

    private static int find(String name, String[] names, int count) {
        Objects.requireNonNull(name, "binding name");
        for (int index = 0; index < count; ++index) if (names[index].equals(name)) return index;
        return -1;
    }

    private static void requireVertexSlot(int slot) {
        if (slot < 0 || slot >= MAXIMUM_VERTEX_BINDINGS) throw new IllegalArgumentException("Vertex slot is invalid");
    }
}
