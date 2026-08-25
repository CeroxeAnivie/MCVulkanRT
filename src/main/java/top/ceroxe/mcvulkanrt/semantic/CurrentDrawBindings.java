package top.ceroxe.mcvulkanrt.semantic;

import java.util.Arrays;
import java.util.Objects;

/** Fixed-capacity current draw state; readable only during the sink callback. */
final class CurrentDrawBindings implements SemanticDrawState {
    private static final int MAXIMUM_VERTEX_BINDINGS = 16;

    private final SemanticStateCatalog catalog;
    private final SemanticResourceId[] vertexBufferResources = new SemanticResourceId[MAXIMUM_VERTEX_BINDINGS];
    private final long[] vertexBufferOffsets = new long[MAXIMUM_VERTEX_BINDINGS];
    private final long[] vertexBufferLengths = new long[MAXIMUM_VERTEX_BINDINGS];
    private final String[] uniformNames;
    private final SemanticResourceId[] uniformResources;
    private final long[] uniformOffsets;
    private final long[] uniformLengths;
    private final boolean[] uniformDynamic;
    private final int[] uniformArrayElements;
    private final boolean[] uniformDynamicHadPersistentValue;
    private final SemanticResourceId[] uniformPreviousResources;
    private final long[] uniformPreviousOffsets;
    private final long[] uniformPreviousLengths;
    private final String[] textureNames;
    private final SemanticResourceId[] textureViews;
    private final SemanticResourceId[] samplers;
    private final int[] textureArrayElements;
    private PipelineState pipeline;
    private SemanticResourceId indexBuffer;
    private IndexEncoding indexEncoding;
    private int uniformCount;
    private int textureCount;
    /** Number of populated vertex slots; maintained at mutation time instead of rescanning 16 slots per draw. */
    private int vertexBufferCount;
    /** State epoch for the draw invariants checked by validateForDraw. */
    private long drawValidationEpoch;
    private long validatedEpoch = Long.MIN_VALUE;
    private boolean validatedIndexed;
    private IndexEncoding validatedEncoding;
    private boolean scissorEnabled;
    private int scissorX;
    private int scissorY;
    private int scissorWidth;
    private int scissorHeight;
    private boolean readable;

    CurrentDrawBindings(SemanticStateCatalog catalog, int maximumNamedBindings) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        if (maximumNamedBindings <= 0) throw new IllegalArgumentException("Named-binding capacity must be positive");
        uniformNames = new String[maximumNamedBindings];
        uniformResources = new SemanticResourceId[maximumNamedBindings];
        uniformOffsets = new long[maximumNamedBindings];
        uniformLengths = new long[maximumNamedBindings];
        uniformDynamic = new boolean[maximumNamedBindings];
        uniformArrayElements = new int[maximumNamedBindings];
        Arrays.fill(uniformArrayElements, -1);
        uniformDynamicHadPersistentValue = new boolean[maximumNamedBindings];
        uniformPreviousResources = new SemanticResourceId[maximumNamedBindings];
        uniformPreviousOffsets = new long[maximumNamedBindings];
        uniformPreviousLengths = new long[maximumNamedBindings];
        textureNames = new String[maximumNamedBindings];
        textureViews = new SemanticResourceId[maximumNamedBindings];
        samplers = new SemanticResourceId[maximumNamedBindings];
        textureArrayElements = new int[maximumNamedBindings];
        Arrays.fill(textureArrayElements, -1);
    }

    PipelineState bindPipeline(PipelineState value) {
        PipelineState interned = catalog.intern(Objects.requireNonNull(value, "value"));
        if (!Objects.equals(pipeline, interned)) {
            pipeline = interned;
            ++drawValidationEpoch;
        }
        return pipeline;
    }

    void bindVertexBuffer(int slot, SemanticResourceId resource, long offset, long length) {
        requireVertexSlot(slot);
        requireSlice(resource, offset, length);
        if (vertexBufferResources[slot] == null) ++vertexBufferCount;
        if (Objects.equals(vertexBufferResources[slot], resource)
                && vertexBufferOffsets[slot] == offset && vertexBufferLengths[slot] == length) return;
        ++drawValidationEpoch;
        vertexBufferResources[slot] = resource;
        vertexBufferOffsets[slot] = offset;
        vertexBufferLengths[slot] = length;
    }

    void unbindVertexBuffer(int slot) {
        requireVertexSlot(slot);
        if (vertexBufferResources[slot] != null) {
            --vertexBufferCount;
            ++drawValidationEpoch;
        }
        vertexBufferResources[slot] = null;
        vertexBufferOffsets[slot] = 0L;
        vertexBufferLengths[slot] = 0L;
    }

    void bindIndexBuffer(SemanticResourceId value, IndexEncoding encoding) {
        if (Objects.equals(indexBuffer, value) && indexEncoding == encoding) return;
        indexBuffer = Objects.requireNonNull(value, "value");
        indexEncoding = Objects.requireNonNull(encoding, "encoding");
        ++drawValidationEpoch;
    }

    void unbindIndexBuffer(IndexEncoding encoding) {
        if (indexBuffer == null && indexEncoding == encoding) return;
        indexBuffer = null;
        indexEncoding = Objects.requireNonNull(encoding, "encoding");
        ++drawValidationEpoch;
    }

    void bindUniform(String name, SemanticResourceId resource, long offset, long length) {
        int index = findOrAppendName(name, uniformNames, uniformCount);
        if (index == uniformCount) ++uniformCount;
        requireSlice(resource, offset, length);
        if (!uniformDynamic[index] && Objects.equals(uniformResources[index], resource)
                && uniformOffsets[index] == offset && uniformLengths[index] == length) return;
        ++drawValidationEpoch;
        uniformResources[index] = resource;
        uniformOffsets[index] = offset;
        uniformLengths[index] = length;
        clearDynamicMarker(index);
    }

    void bindDynamicUniform(String name, SemanticResourceId resource, long offset, long length) {
        int index = findOrAppendName(name, uniformNames, uniformCount);
        boolean existingPersistentValue = index < uniformCount;
        if (!existingPersistentValue) ++uniformCount;
        requireSlice(resource, offset, length);
        if (uniformDynamic[index] && Objects.equals(uniformResources[index], resource)
                && uniformOffsets[index] == offset && uniformLengths[index] == length) return;
        if (!uniformDynamic[index]) {
            uniformDynamic[index] = true;
            uniformDynamicHadPersistentValue[index] = existingPersistentValue;
            if (existingPersistentValue) {
                uniformPreviousResources[index] = uniformResources[index];
                uniformPreviousOffsets[index] = uniformOffsets[index];
                uniformPreviousLengths[index] = uniformLengths[index];
            }
        }
        uniformResources[index] = resource;
        uniformOffsets[index] = offset;
        uniformLengths[index] = length;
        ++drawValidationEpoch;
    }

    void bindTexture(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        int index = findOrAppendName(name, textureNames, textureCount);
        if (index == textureCount) ++textureCount;
        SemanticResourceId checkedView = Objects.requireNonNull(textureView, "textureView");
        SemanticResourceId checkedSampler = Objects.requireNonNull(sampler, "sampler");
        if (Objects.equals(textureViews[index], checkedView) && Objects.equals(samplers[index], checkedSampler)) return;
        textureViews[index] = checkedView;
        samplers[index] = checkedSampler;
        ++drawValidationEpoch;
    }

    void unbindTexture(String name) {
        int index = findName(name, textureNames, textureCount);
        if (index < 0) return;
        int moved = textureCount - index - 1;
        if (moved > 0) {
            System.arraycopy(textureNames, index + 1, textureNames, index, moved);
            System.arraycopy(textureViews, index + 1, textureViews, index, moved);
            System.arraycopy(samplers, index + 1, samplers, index, moved);
        }
        --textureCount;
        textureNames[textureCount] = null;
        textureViews[textureCount] = null;
        samplers[textureCount] = null;
        ++drawValidationEpoch;
    }

    void setScissor(boolean enabled, int x, int y, int width, int height) {
        if (scissorEnabled == enabled && scissorX == x && scissorY == y
                && scissorWidth == width && scissorHeight == height) return;
        scissorEnabled = enabled;
        scissorX = x;
        scissorY = y;
        scissorWidth = width;
        scissorHeight = height;
        ++drawValidationEpoch;
    }

    void validateForDraw(int firstElement, int elementCount, int instanceCount, int firstInstance,
            boolean indexed, IndexEncoding requestedEncoding) {
        if (firstElement < 0 || elementCount < 0 || instanceCount <= 0 || firstInstance < 0) {
            throw new IllegalStateException("Draw range is incomplete");
        }
        if (drawValidationEpoch != validatedEpoch || validatedIndexed != indexed
                || validatedEncoding != requestedEncoding) {
            if (pipeline == null || !pipeline.shaders().executable()) {
                throw new IllegalStateException("Draw state lacks a complete linked shader ABI");
            }
            if (indexed && (indexBuffer == null || indexEncoding != requestedEncoding)) {
                throw new IllegalStateException("Indexed draw does not match its bound index state");
            }
            for (PipelineState.VertexBinding binding : pipeline.vertexBindings()) {
                if (vertexBufferResources[binding.slot()] == null) {
                    throw new IllegalStateException("Pipeline vertex binding is not populated: " + binding.slot());
                }
            }
            validatedEpoch = drawValidationEpoch;
            validatedIndexed = indexed;
            validatedEncoding = requestedEncoding;
        }
    }

    void openCallback() {
        if (readable) throw new IllegalStateException("Draw state callback is already active");
        readable = true;
    }

    void closeCallback() {
        readable = false;
    }

    boolean callbackActive() {
        return readable;
    }

    PipelineState pipelineUnchecked() {
        if (pipeline == null) throw new IllegalStateException("No pipeline is bound");
        return pipeline;
    }

    boolean hasDynamicUniforms() {
        for (int index = 0; index < uniformCount; ++index) {
            if (uniformDynamic[index]) return true;
        }
        return false;
    }

    boolean matchesPipeline(PipelineState expected) {
        return Objects.equals(pipeline, expected);
    }

    boolean matchesVertexBuffer(int slot, SemanticResourceId resource, long offset, long length) {
        requireVertexSlot(slot);
        return resource.equals(vertexBufferResources[slot]) && offset == vertexBufferOffsets[slot]
                && length == vertexBufferLengths[slot];
    }

    boolean hasNoVertexBuffer(int slot) {
        requireVertexSlot(slot);
        return vertexBufferResources[slot] == null;
    }

    boolean matchesIndexBuffer(SemanticResourceId resource, IndexEncoding encoding) {
        return resource.equals(indexBuffer) && encoding == indexEncoding;
    }

    boolean hasNoIndexBuffer() {
        return indexBuffer == null;
    }

    boolean matchesUniform(String name, SemanticResourceId resource, long offset, long length) {
        int index = findName(name, uniformNames, uniformCount);
        return index >= 0 && resource.equals(uniformResources[index]) && offset == uniformOffsets[index]
                && length == uniformLengths[index];
    }

    boolean matchesPersistentUniform(String name, SemanticResourceId resource, long offset, long length) {
        int index = findName(name, uniformNames, uniformCount);
        if (index < 0) return false;
        if (uniformDynamic[index] && uniformDynamicHadPersistentValue[index]) {
            return resource.equals(uniformPreviousResources[index]) && offset == uniformPreviousOffsets[index]
                    && length == uniformPreviousLengths[index];
        }
        return !uniformDynamic[index] && resource.equals(uniformResources[index]) && offset == uniformOffsets[index]
                && length == uniformLengths[index];
    }

    boolean matchesTexture(String name, SemanticResourceId textureView, SemanticResourceId sampler) {
        int index = findName(name, textureNames, textureCount);
        return index >= 0 && textureView.equals(textureViews[index]) && sampler.equals(samplers[index]);
    }

    boolean matchesScissor(boolean enabled, int x, int y, int width, int height) {
        return scissorEnabled == enabled && scissorX == x && scissorY == y && scissorWidth == width
                && scissorHeight == height;
    }

    int persistentUniformCountUnchecked() {
        int count = 0;
        for (int index = 0; index < uniformCount; ++index) {
            if (!uniformDynamic[index] || uniformDynamicHadPersistentValue[index]) ++count;
        }
        return count;
    }

    void clearDynamicUniforms() {
        boolean changed = false;
        for (int index = uniformCount - 1; index >= 0; --index) {
            if (!uniformDynamic[index]) continue;
            changed = true;
            if (uniformDynamicHadPersistentValue[index]) {
                uniformResources[index] = uniformPreviousResources[index];
                uniformOffsets[index] = uniformPreviousOffsets[index];
                uniformLengths[index] = uniformPreviousLengths[index];
                clearDynamicMarker(index);
            } else {
                removeUniform(index);
            }
        }
        if (changed) ++drawValidationEpoch;
    }

    @Override
    public long bindingStateToken() {
        requireReadable();
        return drawValidationEpoch;
    }

    boolean references(SemanticResourceId id) {
        for (SemanticResourceId resource : vertexBufferResources) {
            if (id.equals(resource)) return true;
        }
        if (id.equals(indexBuffer)) return true;
        for (int i = 0; i < uniformCount; ++i) {
            if (uniformResources[i].equals(id)
                    || uniformDynamic[i] && uniformDynamicHadPersistentValue[i]
                            && uniformPreviousResources[i].equals(id)) return true;
        }
        for (int i = 0; i < textureCount; ++i) {
            if (textureViews[i].equals(id) || samplers[i].equals(id)) return true;
        }
        return false;
    }

    void clear() {
        pipeline = null;
        Arrays.fill(vertexBufferResources, null);
        Arrays.fill(vertexBufferOffsets, 0L);
        Arrays.fill(vertexBufferLengths, 0L);
        indexBuffer = null;
        indexEncoding = null;
        Arrays.fill(uniformNames, 0, uniformCount, null);
        Arrays.fill(uniformResources, 0, uniformCount, null);
        Arrays.fill(uniformOffsets, 0, uniformCount, 0L);
        Arrays.fill(uniformLengths, 0, uniformCount, 0L);
        Arrays.fill(uniformDynamic, 0, uniformCount, false);
        Arrays.fill(uniformArrayElements, 0, uniformCount, -1);
        Arrays.fill(uniformDynamicHadPersistentValue, 0, uniformCount, false);
        Arrays.fill(uniformPreviousResources, 0, uniformCount, null);
        Arrays.fill(uniformPreviousOffsets, 0, uniformCount, 0L);
        Arrays.fill(uniformPreviousLengths, 0, uniformCount, 0L);
        uniformCount = 0;
        vertexBufferCount = 0;
        ++drawValidationEpoch;
        Arrays.fill(textureNames, 0, textureCount, null);
        Arrays.fill(textureViews, 0, textureCount, null);
        Arrays.fill(samplers, 0, textureCount, null);
        Arrays.fill(textureArrayElements, 0, textureCount, -1);
        textureCount = 0;
        setScissor(false, 0, 0, 0, 0);
    }

    @Override
    public PipelineState pipeline() {
        requireReadable();
        return pipeline;
    }

    @Override
    public int vertexBufferCount() {
        requireReadable();
        return vertexBufferCountUnchecked();
    }

    int vertexBufferCountUnchecked() {
        return vertexBufferCount;
    }

    int uniformCountUnchecked() {
        return uniformCount;
    }

    int textureCountUnchecked() {
        return textureCount;
    }

    boolean hasIndexBufferUnchecked() {
        return indexBuffer != null;
    }

    IndexEncoding indexEncodingUnchecked() {
        return indexEncoding;
    }

    @Override
    public int vertexBufferSlot(int index) {
        requireReadable();
        return vertexSlotAt(index);
    }

    @Override
    public SemanticResourceId vertexBufferResource(int index) {
        requireReadable();
        return vertexBufferResources[vertexSlotAt(index)];
    }

    @Override
    public long vertexBufferOffset(int index) {
        requireReadable();
        return vertexBufferOffsets[vertexSlotAt(index)];
    }

    @Override
    public long vertexBufferLength(int index) {
        requireReadable();
        return vertexBufferLengths[vertexSlotAt(index)];
    }

    @Override
    public SemanticResourceId indexBuffer() {
        requireReadable();
        return indexBuffer;
    }

    @Override
    public IndexEncoding indexEncoding() {
        requireReadable();
        return indexEncoding;
    }

    @Override
    public int uniformCount() {
        requireReadable();
        return uniformCount;
    }

    @Override
    public String uniformName(int index) {
        requireReadable();
        requireIndex(index, uniformCount);
        return uniformNames[index];
    }

    @Override
    public SemanticResourceId uniformResource(int index) {
        requireReadable();
        requireIndex(index, uniformCount);
        return uniformResources[index];
    }

    @Override
    public long uniformOffset(int index) {
        requireReadable();
        requireIndex(index, uniformCount);
        return uniformOffsets[index];
    }

    @Override
    public long uniformLength(int index) {
        requireReadable();
        requireIndex(index, uniformCount);
        return uniformLengths[index];
    }

    @Override
    public boolean uniformDynamic(int index) {
        requireReadable();
        requireIndex(index, uniformCount);
        return uniformDynamic[index];
    }

    @Override
    public int uniformArrayElement(int index) {
        requireReadable();
        requireIndex(index, uniformCount);
        return uniformArrayElements[index];
    }

    @Override
    public int textureCount() {
        requireReadable();
        return textureCount;
    }

    @Override
    public String textureName(int index) {
        requireReadable();
        requireIndex(index, textureCount);
        return textureNames[index];
    }

    @Override
    public SemanticResourceId textureView(int index) {
        requireReadable();
        requireIndex(index, textureCount);
        return textureViews[index];
    }

    @Override
    public SemanticResourceId sampler(int index) {
        requireReadable();
        requireIndex(index, textureCount);
        return samplers[index];
    }

    @Override
    public int textureArrayElement(int index) {
        requireReadable();
        requireIndex(index, textureCount);
        return textureArrayElements[index];
    }

    @Override
    public boolean scissorEnabled() {
        requireReadable();
        return scissorEnabled;
    }

    @Override
    public int scissorX() {
        requireReadable();
        return scissorX;
    }

    @Override
    public int scissorY() {
        requireReadable();
        return scissorY;
    }

    @Override
    public int scissorWidth() {
        requireReadable();
        return scissorWidth;
    }

    @Override
    public int scissorHeight() {
        requireReadable();
        return scissorHeight;
    }

    private int findOrAppendName(String name, String[] names, int count) {
        Objects.requireNonNull(name, "name");
        int existing = findName(name, names, count);
        if (existing >= 0) return existing;
        if (count == names.length) throw new IllegalStateException("Named-binding capacity exceeded");
        names[count] = name;
        return count;
    }

    private void clearDynamicMarker(int index) {
        uniformDynamic[index] = false;
        uniformDynamicHadPersistentValue[index] = false;
        uniformPreviousResources[index] = null;
        uniformPreviousOffsets[index] = 0L;
        uniformPreviousLengths[index] = 0L;
    }

    private void removeUniform(int index) {
        int moved = uniformCount - index - 1;
        if (moved > 0) {
            System.arraycopy(uniformNames, index + 1, uniformNames, index, moved);
            System.arraycopy(uniformResources, index + 1, uniformResources, index, moved);
            System.arraycopy(uniformOffsets, index + 1, uniformOffsets, index, moved);
            System.arraycopy(uniformLengths, index + 1, uniformLengths, index, moved);
            System.arraycopy(uniformDynamic, index + 1, uniformDynamic, index, moved);
            System.arraycopy(uniformDynamicHadPersistentValue, index + 1,
                    uniformDynamicHadPersistentValue, index, moved);
            System.arraycopy(uniformPreviousResources, index + 1, uniformPreviousResources, index, moved);
            System.arraycopy(uniformPreviousOffsets, index + 1, uniformPreviousOffsets, index, moved);
            System.arraycopy(uniformPreviousLengths, index + 1, uniformPreviousLengths, index, moved);
        }
        --uniformCount;
        uniformNames[uniformCount] = null;
        uniformResources[uniformCount] = null;
        uniformOffsets[uniformCount] = 0L;
        uniformLengths[uniformCount] = 0L;
        clearDynamicMarker(uniformCount);
    }

    private static int findName(String name, String[] names, int count) {
        Objects.requireNonNull(name, "name");
        for (int i = 0; i < count; ++i) {
            if (names[i].equals(name)) return i;
        }
        return -1;
    }

    private int vertexSlotAt(int index) {
        requireIndex(index, vertexBufferCountUnchecked());
        int current = 0;
        for (int slot = 0; slot < vertexBufferResources.length; ++slot) {
            if (vertexBufferResources[slot] != null && current++ == index) return slot;
        }
        throw new AssertionError("Validated vertex index was not found");
    }

    private void requireReadable() {
        if (!readable) throw new IllegalStateException("Draw state escaped its synchronous callback");
    }

    private static void requireSlice(SemanticResourceId resource, long offset, long length) {
        Objects.requireNonNull(resource, "resource");
        if (offset < 0L || length < 0L) throw new IllegalArgumentException("Buffer slice range is invalid");
    }

    private static void requireVertexSlot(int slot) {
        if (slot < 0 || slot >= MAXIMUM_VERTEX_BINDINGS) {
            throw new IllegalArgumentException("Vertex binding slot is out of range");
        }
    }

    private static void requireIndex(int index, int count) {
        if (index < 0 || index >= count) throw new IndexOutOfBoundsException(index);
    }
}
