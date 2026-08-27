package top.ceroxe.mcvulkanrt.semantic;

/**
 * Immutable ownership table published at a resource write boundary.  Draw
 * bindings retain this table by reference instead of scanning and slicing the
 * live ledger on the render thread; the worker later checks lease revisions
 * and exact byte coverage against the same snapshot.
 */
public final class SemanticOwnershipSnapshot {
    private final long bufferId;
    private final long generation;
    private final SemanticOwnedRange[] segments;
    private volatile long cachedStableHash;
    private volatile boolean stableHashCached;

    public SemanticOwnershipSnapshot(long bufferId, long generation, SemanticOwnedRange[] segments) {
        this.bufferId = bufferId;
        this.generation = generation;
        this.segments = segments == null ? new SemanticOwnedRange[0] : segments.clone();
        for (SemanticOwnedRange segment : this.segments) {
            if (segment == null || segment.range().bufferId() != bufferId
                    || segment.range().generation() != generation) {
                throw new IllegalArgumentException("ownership snapshot segment does not match resource revision");
            }
        }
    }

    public long bufferId() { return bufferId; }
    public long generation() { return generation; }
    public SemanticOwnedRange[] segments() { return segments.clone(); }

    /** Package-local immutable array view used by the worker reducer. */
    SemanticOwnedRange[] segmentsView() { return segments; }

    public boolean complete() {
        return bufferId > 0L && generation > 0L && segments.length > 0;
    }

    public boolean covers(long offset, long length) {
        if (!complete() || offset < 0L || length < 0L) return false;
        long end;
        try { end = Math.addExact(offset, length); }
        catch (ArithmeticException overflow) { return false; }
        long cursor = offset;
        while (cursor < end) {
            long next = cursor;
            for (SemanticOwnedRange segment : segments) {
                if (!segment.complete() || segment.range().offset() > cursor) continue;
                long segmentEnd;
                try { segmentEnd = Math.addExact(segment.range().offset(), segment.range().length()); }
                catch (ArithmeticException overflow) { continue; }
                if (segmentEnd > next) next = Math.min(end, segmentEnd);
            }
            if (next <= cursor) return false;
            cursor = next;
        }
        return true;
    }

    public long stableHash() {
        if (stableHashCached) return cachedStableHash;
        long value = bufferId ^ generation ^ segments.length;
        for (SemanticOwnedRange segment : segments) value = Long.rotateLeft(value ^ segment.stableHash(), 9);
        cachedStableHash = value;
        stableHashCached = true;
        return value;
    }
}
