package top.ceroxe.mcvulkanrt.semantic;

/**
 * Bounded ownership witnesses for a declared buffer read interval. A mapped
 * ring buffer may be written in several disjoint leases; retaining those
 * leases lets the draw oracle prove the exact interval without manufacturing
 * a contiguous copy of the backing allocation.
 */
public record SemanticOwnedRangeSet(SemanticBufferRange declaredRange, SemanticOwnedRange[] segments) {
    public SemanticOwnedRangeSet {
        segments = segments == null ? new SemanticOwnedRange[0] : segments.clone();
        if (declaredRange == null) throw new IllegalArgumentException("declared range is required");
        for (SemanticOwnedRange segment : segments) {
            if (segment == null || segment.range().bufferId() != declaredRange.bufferId()
                    || segment.range().generation() != declaredRange.generation()) {
                throw new IllegalArgumentException("ownership segment does not belong to declared range");
            }
        }
    }

    @Override public SemanticOwnedRange[] segments() { return segments.clone(); }

    /** Package-local immutable array view used by the worker reducer. */
    SemanticOwnedRange[] segmentsView() { return segments; }

    public boolean complete() {
        if (declaredRange.length() <= 0L || segments.length == 0) return false;
        // This method is exercised on dynamic uniform bindings.  A stream
        // pipeline allocates an iterator/lambda object on some JDKs; the
        // fixed loop preserves the same fail-closed rule without adding work
        // to the capture thread's hot path.
        for (SemanticOwnedRange segment : segments) {
            if (segment == null || !segment.complete()) return false;
        }
        return true;
    }

    public boolean coversDeclaredRange() {
        return covers(declaredRange.offset(), declaredRange.length());
    }

    public boolean covers(long offset, long length) {
        if (offset < declaredRange.offset() || length < 0L) return false;
        long declaredEnd;
        long end;
        try {
            declaredEnd = Math.addExact(declaredRange.offset(), declaredRange.length());
            end = Math.addExact(offset, length);
        } catch (ArithmeticException overflow) {
            return false;
        }
        if (end > declaredEnd) return false;
        long cursor = offset;
        while (cursor < end) {
            long next = cursor;
            for (SemanticOwnedRange segment : segments) {
                if (segment.complete() && segment.range().offset() <= cursor) {
                    long segmentEnd;
                    try {
                        segmentEnd = Math.addExact(segment.range().offset(), segment.range().length());
                    } catch (ArithmeticException overflow) {
                        continue;
                    }
                    if (segmentEnd > next) next = Math.min(end, segmentEnd);
                }
            }
            if (next <= cursor) return false;
            cursor = next;
        }
        return true;
    }

    public long stableHash() {
        long value = declaredRange.stableHash();
        for (SemanticOwnedRange segment : segments) value ^= segment.stableHash();
        return value;
    }
}
