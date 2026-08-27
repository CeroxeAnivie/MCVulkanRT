package top.ceroxe.mcvulkanrt.semantic;

/** Binding-time range declaration backed by one immutable ownership snapshot. */
public record SemanticOwnershipBinding(SemanticBufferRange declaredRange,
        SemanticOwnershipSnapshot snapshot) {
    public SemanticOwnershipBinding {
        if (declaredRange == null || snapshot == null
                || declaredRange.bufferId() != snapshot.bufferId()
                || declaredRange.generation() != snapshot.generation()) {
            throw new IllegalArgumentException("ownership binding does not match snapshot");
        }
    }

    public boolean complete() {
        // The declaration may be a whole backing buffer (index binding) or a
        // vertex envelope. Exact draw coverage is checked by the oracle.
        return declaredRange.length() > 0L && snapshot.complete();
    }

    public boolean covers(long offset, long length) {
        if (offset < declaredRange.offset() || length < 0L) return false;
        try {
            if (Math.addExact(offset, length) > Math.addExact(declaredRange.offset(), declaredRange.length())) {
                return false;
            }
        } catch (ArithmeticException overflow) {
            return false;
        }
        return snapshot.covers(offset, length);
    }

    public long stableHash() {
        return declaredRange.stableHash() ^ snapshot.stableHash();
    }
}
