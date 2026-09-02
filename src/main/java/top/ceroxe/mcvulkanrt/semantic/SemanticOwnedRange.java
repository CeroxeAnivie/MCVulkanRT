package top.ceroxe.mcvulkanrt.semantic;

/**
 * A buffer range together with the ownership proof that makes the range
 * readable after the G1 callback has returned.
 */
public record SemanticOwnedRange(SemanticBufferRange range, NativeReadLease lease) {
    public SemanticOwnedRange {
        if (range == null || lease == null) {
            throw new IllegalArgumentException("owned range requires a range and lease");
        }
        if (lease.kind() != NativeReadLease.Kind.UNAVAILABLE && lease.length() < range.length()) {
            throw new IllegalArgumentException("owned lease is shorter than its range");
        }
    }

    public boolean complete() {
        return range.length() > 0L && lease.readable();
    }

    public boolean covers(long offset, long length) {
        if (!complete() || offset < range.offset() || length < 0L) return false;
        try {
            return Math.addExact(offset, length) <= Math.addExact(range.offset(), range.length());
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    public long stableHash() {
        // Lease storage may transition from READ_THROUGH to OWNED_COPY (or
        // become unreadable) while a package is being sealed.  Content
        // fingerprints are therefore not stable identity.  Use the lease's
        // immutable ownership id so source witnesses remain reproducible
        // across that representation transition; readability is validated
        // separately by the package and replay oracle.
        long leaseIdentity = lease.ownershipId() ^ lease.length();
        return range.stableHash() ^ Long.rotateLeft(leaseIdentity, 17);
    }
}
