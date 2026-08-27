package top.ceroxe.mcvulkanrt.capture;

/** Internal marker used to distinguish read mappings from write mappings. */
public interface BorrowedMappedViewState {
    void mcvulkanrt$markWritable();

    /**
     * Marks an exact range written through a long-lived mapped view. Native
     * memCopy does not advance a ByteBuffer cursor, so close cannot infer the
     * dirty range from position/limit alone.
     */
    default void mcvulkanrt$recordWrittenRange(long offset, long length) {
    }

    /** Marks a mapping whose backing address remains valid after view close. */
    default void mcvulkanrt$markPersistent() {
    }

    /**
     * Marks a transient upload mapping whose source bytes are reported by the
     * enclosing upload callback.  The mapped-view close hook must not publish
     * a second read-through lease for that same allocation.
     */
    default void mcvulkanrt$markTransientUpload() {
    }
}
