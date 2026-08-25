package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Read-only access to bytes whose ownership was explicitly raised by the semantic layer. */
public interface SemanticAssetView {
    boolean hasKnownContent(SemanticContentSlice source);

    void readKnown(SemanticContentSlice source, ByteBuffer destination);

    /** Reads one owned scalar without allocating a temporary semantic-side buffer. */
    int readIntKnown(SemanticContentSlice source, long relativeOffset, ByteOrder order);

    /** Scalar diagnostic only; implementations must not expose backing pages or source objects. */
    default long ownedBytes() {
        return 0L;
    }
}
