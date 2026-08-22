package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;

/** Read-only access to bytes whose ownership was explicitly raised by the semantic layer. */
public interface SemanticAssetView {
    boolean hasKnownContent(SemanticContentSlice source);

    void readKnown(SemanticContentSlice source, ByteBuffer destination);

    /** Scalar diagnostic only; implementations must not expose backing pages or source objects. */
    default long ownedBytes() {
        return 0L;
    }
}
