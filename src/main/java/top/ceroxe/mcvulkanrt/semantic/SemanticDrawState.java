package top.ceroxe.mcvulkanrt.semantic;

/** Stack-scoped complete state associated with one physical draw callback. */
public interface SemanticDrawState {
    /**
     * Monotonic token for the complete binding state visible to this draw callback. Reducers can
     * use it to reuse an already frozen binding tuple; external implementations retain the
     * defensive field comparison by returning the sentinel.
     */
    default long bindingStateToken() {
        return Long.MIN_VALUE;
    }

    PipelineState pipeline();

    int vertexBufferCount();

    int vertexBufferSlot(int index);

    SemanticResourceId vertexBufferResource(int index);

    long vertexBufferOffset(int index);

    long vertexBufferLength(int index);

    SemanticResourceId indexBuffer();

    /** Exact byte offset of the captured index binding, when available. */
    default long indexBufferOffset() { return 0L; }

    /** Exact byte length of the captured index binding, or negative when unavailable. */
    default long indexBufferLength() { return -1L; }

    IndexEncoding indexEncoding();

    int uniformCount();

    String uniformName(int index);

    SemanticResourceId uniformResource(int index);

    long uniformOffset(int index);

    long uniformLength(int index);

    /** True only for an immediate binding whose lifetime ends with this physical draw. */
    default boolean uniformDynamic(int index) {
        return false;
    }

    default int uniformArrayElement(int index) {
        return -1;
    }

    int textureCount();

    String textureName(int index);

    SemanticResourceId textureView(int index);

    SemanticResourceId sampler(int index);

    default int textureArrayElement(int index) {
        return -1;
    }

    boolean scissorEnabled();

    int scissorX();

    int scissorY();

    int scissorWidth();

    int scissorHeight();

    enum IndexEncoding {
        UINT16(2),
        UINT32(4);

        private final int bytes;

        IndexEncoding(int bytes) {
            this.bytes = bytes;
        }

        public int bytes() {
            return bytes;
        }
    }
}
