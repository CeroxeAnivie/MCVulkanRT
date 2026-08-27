package top.ceroxe.mcvulkanrt.capture;

/** Bounded append facts from CFR's staging buffer; no native storage escapes. */
public interface BorrowedStagingBufferHandle {
    long mcvulkanrt$offset();

    long mcvulkanrt$size();

    Object mcvulkanrt$owner();
}

