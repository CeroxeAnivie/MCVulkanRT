package top.ceroxe.mcvulkanrt.semantic;

/** Source ownership and destination range for a buffer copy fact. */
public record SemanticCopyFacts(SemanticBufferRange destination, NativeReadLease sourceLease) {
    public SemanticCopyFacts {
        if (destination == null || sourceLease == null) {
            throw new IllegalArgumentException("copy facts require destination and source lease");
        }
    }

    public long stableHash() {
        return destination.stableHash() ^ (sourceLease.length() * 0x9E3779B97F4A7C15L)
                ^ Long.rotateLeft(sourceLease.ownershipId(), 17);
    }
}
