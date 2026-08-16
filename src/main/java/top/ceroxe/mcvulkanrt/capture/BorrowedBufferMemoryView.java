package top.ceroxe.mcvulkanrt.capture;

import java.nio.ByteBuffer;

/** Direct access to a buffer's already-existing persistent CPU mapping. */
public interface BorrowedBufferMemoryView {
    ByteBuffer mcvulkanrt$mappedMemory();
}
