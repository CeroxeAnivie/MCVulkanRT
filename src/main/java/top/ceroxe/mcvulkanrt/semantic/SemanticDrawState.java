package top.ceroxe.mcvulkanrt.semantic;

/** Stack-scoped complete state associated with one physical draw callback. */
public interface SemanticDrawState {
    PipelineState pipeline();

    int vertexBufferCount();

    int vertexBufferSlot(int index);

    SemanticResourceId vertexBufferResource(int index);

    long vertexBufferOffset(int index);

    long vertexBufferLength(int index);

    SemanticResourceId indexBuffer();

    IndexEncoding indexEncoding();

    int uniformCount();

    String uniformName(int index);

    SemanticResourceId uniformResource(int index);

    long uniformOffset(int index);

    long uniformLength(int index);

    int textureCount();

    String textureName(int index);

    SemanticResourceId textureView(int index);

    SemanticResourceId sampler(int index);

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
