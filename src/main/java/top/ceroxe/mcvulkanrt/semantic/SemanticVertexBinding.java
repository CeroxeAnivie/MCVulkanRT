package top.ceroxe.mcvulkanrt.semantic;

/**
 * Primitive binding-time proof for one vertex slot.  It is intentionally
 * attached to VERTEX_BIND, never rebuilt for every draw; the worker reuses it
 * when calculating each direct, multi, or indirect read range.
 */
public record SemanticVertexBinding(SemanticBufferRange declaredRange, SemanticOwnershipSnapshot ownership,
        int stride, int stepRate, int uvOffset, int uvFormatOrdinal, SemanticVertexAttribute[] attributes) {
    public SemanticVertexBinding(SemanticBufferRange declaredRange, SemanticOwnershipSnapshot ownership,
            int stride, int stepRate, int uvOffset, int uvFormatOrdinal) {
        this(declaredRange, ownership, stride, stepRate, uvOffset, uvFormatOrdinal, new SemanticVertexAttribute[0]);
    }

    public SemanticVertexBinding {
        if (declaredRange == null || ownership == null || stride < 0 || stepRate < 0
                || uvOffset < -1 || uvFormatOrdinal < -1
                || declaredRange.bufferId() != ownership.bufferId()
                || declaredRange.generation() != ownership.generation()) {
            throw new IllegalArgumentException("invalid vertex binding proof");
        }
        attributes = attributes == null ? new SemanticVertexAttribute[0] : attributes.clone();
        for (SemanticVertexAttribute attribute : attributes) {
            if (attribute == null || attribute.offset() >= stride) throw new IllegalArgumentException("invalid vertex attribute");
        }
    }

    /** Compatibility constructor for bindings that do not expose UV metadata. */
    public SemanticVertexBinding(SemanticBufferRange declaredRange, SemanticOwnershipSnapshot ownership,
            int stride, int stepRate) {
        this(declaredRange, ownership, stride, stepRate, -1, -1, new SemanticVertexAttribute[0]);
    }

    /** Compatibility constructor for narrow, single-range host fixtures. */
    public SemanticVertexBinding(SemanticOwnedRange range, int stride, int stepRate) {
        this(range == null ? null : range.range(), new SemanticOwnershipSnapshot(
                range == null ? 0L : range.range().bufferId(), range == null ? 0L : range.range().generation(),
                range == null ? new SemanticOwnedRange[0] : new SemanticOwnedRange[]{range}), stride, stepRate,
                -1, -1, new SemanticVertexAttribute[0]);
    }

    @Override public SemanticVertexAttribute[] attributes() { return attributes.clone(); }

    public SemanticOwnedRange[] witnesses() { return ownership.segments(); }

    /** Package-local immutable array view used by the replay and audit workers. */
    SemanticOwnedRange[] witnessesView() { return ownership.segmentsView(); }

    public boolean complete() {
        // The declared GpuBufferSlice is a binding envelope, not proof that
        // every byte in it is read by the draw.  The oracle proves the exact
        // draw interval later; requiring full envelope coverage here would
        // reject valid partial ownership snapshots.
        return declaredRange.length() > 0L && stride > 0 && ownership.complete();
    }

    public SemanticOwnedRange range() {
        SemanticOwnedRange[] witnesses = ownership.segments();
        return witnesses.length == 1 ? witnesses[0] : null;
    }

    /** Proves a draw's byte interval using the bounded union of owned segments. */
    public boolean covers(long offset, long length) {
        if (offset < 0L || length < 0L || declaredRange.offset() > offset
                || offset > declaredRange.offset() + declaredRange.length()
                || length > declaredRange.offset() + declaredRange.length() - offset) return false;
        if (length == 0L) return true;
        long cursor = offset;
        long end = offset + length;
        while (cursor < end) {
            long next = cursor;
            for (SemanticOwnedRange witness : ownership.segments()) {
                if (witness.complete() && witness.range().offset() <= cursor) {
                    long witnessEnd;
                    try { witnessEnd = Math.addExact(witness.range().offset(), witness.range().length()); }
                    catch (ArithmeticException overflow) { continue; }
                    if (witnessEnd > next) next = Math.min(end, witnessEnd);
                }
            }
            if (next <= cursor) return false;
            cursor = next;
        }
        return true;
    }

    public long stableHash() {
        long value = declaredRange.stableHash() ^ ownership.stableHash() ^ ((long)stride << 32) ^ stepRate
                ^ ((long)uvOffset << 16) ^ uvFormatOrdinal;
        for (SemanticVertexAttribute attribute : attributes) value = Long.rotateLeft(value ^ attribute.stableHash(), 7);
        return value;
    }
}
