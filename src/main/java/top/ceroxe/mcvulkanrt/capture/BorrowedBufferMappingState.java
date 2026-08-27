package top.ceroxe.mcvulkanrt.capture;

/** Exposes the storage lifetime fact needed by a mapped-view relay. */
public interface BorrowedBufferMappingState {
    boolean mcvulkanrt$isPersistentMapping();
}
