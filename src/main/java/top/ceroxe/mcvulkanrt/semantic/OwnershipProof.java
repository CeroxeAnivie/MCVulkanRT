package top.ceroxe.mcvulkanrt.semantic;

/** Bounded ownership evidence attached to one immutable semantic package. */
public record OwnershipProof(long ownedBytes, long readThroughBytes, long leaseCount, long unavailableLeases) {
    public boolean valid() {
        return ownedBytes >= 0L && readThroughBytes >= 0L && leaseCount >= 0L
                && unavailableLeases >= 0L && unavailableLeases == 0L;
    }
}
