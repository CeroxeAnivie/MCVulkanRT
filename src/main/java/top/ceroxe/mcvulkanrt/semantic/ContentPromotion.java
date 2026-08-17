package top.ceroxe.mcvulkanrt.semantic;

/** Result of one explicit borrowed-to-owned content operation. */
public record ContentPromotion(long resourceVersion, boolean changed, long sourceBytesCopied,
        long newlyOwnedBytes) {
    public ContentPromotion {
        if (resourceVersion < 0L || sourceBytesCopied < 0L || newlyOwnedBytes < 0L) {
            throw new IllegalArgumentException("Negative content promotion accounting");
        }
        if (!changed && (sourceBytesCopied != 0L || newlyOwnedBytes != 0L)) {
            throw new IllegalArgumentException("Unchanged content cannot copy or allocate owned bytes");
        }
    }
}
