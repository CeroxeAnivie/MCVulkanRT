package top.ceroxe.mcvulkanrt.capture;

/** Internal marker used to distinguish read mappings from write mappings. */
public interface BorrowedMappedViewState {
    void mcvulkanrt$markWritable();
}
