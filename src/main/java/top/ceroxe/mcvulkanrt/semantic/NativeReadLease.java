package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A bounded byte range that can be consumed after the synchronous G1 callback.
 *
 * <p>Transient call arguments are promoted exactly once into an owned byte
 * range.  Persistent mapped storage uses a read-through lease instead: the
 * worker reads the existing native mapping only while the resource revision is
 * unchanged.  A later write or close invalidates the lease and the package is
 * rejected rather than replaying the wrong bytes.</p>
 */
public final class NativeReadLease {
    private static final AtomicLong IDS = new AtomicLong();
    private static final NativeReadLease EMPTY_OWNED = new NativeReadLease(Kind.OWNED_COPY,
            ByteBuffer.allocate(0).asReadOnlyBuffer(), null, 0L, 0L, null,
            IDS.incrementAndGet(), 0L, 0L);
    public enum Kind {
        OWNED_COPY,
        READ_THROUGH,
        UNAVAILABLE
    }

    /** Mutable only on the synchronous capture thread; fields are volatile for worker validation. */
    public static final class State {
        private volatile long revision;
        private volatile boolean open = true;
        private volatile long ownershipId = IDS.incrementAndGet();
        private volatile long invalidationVersion;
        /*
         * Invalidation ranges are a bounded interval index, not semantic
         * events.  The old copy-on-write InvalidatedRange[] implementation
         * allocated an array and one object per mapped commit.  A dynamic
         * uniform ring can commit thousands of times per frame, turning that
         * bookkeeping into a measurable GC source. Keep two fixed primitive
         * tables and merge into the inactive one; no commit allocates.
         */
        private static final int MAX_INVALIDATED_RANGES = 512;
        private volatile InvalidationTable activeInvalidations = new InvalidationTable(MAX_INVALIDATED_RANGES);
        private InvalidationTable scratchInvalidations = new InvalidationTable(MAX_INVALIDATED_RANGES);

        public long revision() {
            return revision;
        }

        public synchronized void advance() {
            revision = Math.addExact(revision, 1L);
            ownershipId = IDS.incrementAndGet();
            invalidationVersion = 0L;
            activeInvalidations.count = 0;
        }

        /** Invalidates only bytes touched by a later mapped write. */
        public synchronized void invalidateRange(long offset, long length) {
            if (!open || offset < 0L || length <= 0L) return;
            long end;
            try {
                end = Math.addExact(offset, length);
            } catch (ArithmeticException overflow) {
                open = false;
                return;
            }
            long version = Math.addExact(invalidationVersion, 1L);
            int count = 0;
            long mergedStart = offset;
            long mergedEnd = end;
            long mergedVersion = version;
            boolean inserted = false;
            InvalidationTable current = activeInvalidations;
            InvalidationTable merged = scratchInvalidations;
            for (int index = 0; index < current.count; index++) {
                long rangeStart = current.starts[index];
                long rangeEnd = current.ends[index];
                long rangeVersion = current.versions[index];
                // Touching ranges are adjacent, not overlapping.  Keeping
                // this boundary inclusive would merge [0,256) and [256,512)
                // into one invalidation and incorrectly kill the first lease.
                if (rangeEnd <= mergedStart) {
                    if (count >= MAX_INVALIDATED_RANGES) {
                        open = false;
                        return;
                    }
                    merged.starts[count] = rangeStart;
                    merged.ends[count] = rangeEnd;
                    merged.versions[count++] = rangeVersion;
                } else if (mergedEnd <= rangeStart) {
                    if (!inserted) {
                        if (count >= MAX_INVALIDATED_RANGES) {
                            open = false;
                            return;
                        }
                        merged.starts[count] = mergedStart;
                        merged.ends[count] = mergedEnd;
                        merged.versions[count++] = mergedVersion;
                        inserted = true;
                    }
                    if (count >= MAX_INVALIDATED_RANGES) {
                        open = false;
                        return;
                    }
                    merged.starts[count] = rangeStart;
                    merged.ends[count] = rangeEnd;
                    merged.versions[count++] = rangeVersion;
                } else {
                    mergedStart = Math.min(mergedStart, rangeStart);
                    mergedEnd = Math.max(mergedEnd, rangeEnd);
                    mergedVersion = version;
                }
            }
            if (!inserted) {
                if (count >= MAX_INVALIDATED_RANGES) {
                    open = false;
                    return;
                }
                merged.starts[count] = mergedStart;
                merged.ends[count] = mergedEnd;
                merged.versions[count++] = mergedVersion;
            }
            merged.count = count;
            activeInvalidations = merged;
            scratchInvalidations = current;
            invalidationVersion = version;
        }

        public void close() {
            open = false;
        }

        /**
         * Stabilizes every live read-through lease before the backing resource
         * is closed.  A close is a hard lifetime boundary: packages already
         * published may still be waiting in the bounded worker queue, so
         * invalidating their native views would turn a valid in-call borrow
         * into a false stale-resource rejection.  Promotion happens only at
         * this explicit boundary and is limited to the leases retained by
         * this state; ordinary mapped writes continue to use read-through
         * views without a full backing-buffer copy.
         */
        private long ownershipId() {
            return ownershipId;
        }

        private boolean valid(long expectedRevision, long offset, long length,
                long expectedInvalidationVersion) {
            if (!open || revision != expectedRevision || offset < 0L || length < 0L) return false;
            long versionBefore = invalidationVersion;
            if (expectedInvalidationVersion == versionBefore
                    && invalidationVersion == versionBefore) return true;
            long end;
            try {
                end = Math.addExact(offset, length);
            } catch (ArithmeticException overflow) {
                return false;
            }
            InvalidationTable table = activeInvalidations;
            for (int index = 0; index < table.count; index++) {
                if (table.versions[index] > expectedInvalidationVersion
                        && offset < table.ends[index] && table.starts[index] < end) return false;
            }
            return true;
        }

        private long invalidationVersion() {
            return invalidationVersion;
        }

        private static final class InvalidationTable {
            private final long[] starts;
            private final long[] ends;
            private final long[] versions;
            private volatile int count;

            private InvalidationTable(int capacity) {
                starts = new long[capacity];
                ends = new long[capacity];
                versions = new long[capacity];
            }
        }
    }

    private volatile Kind kind;
    private volatile ByteBuffer bytes;
    private volatile State state;
    private final long expectedRevision;
    private final long length;
    private volatile String failure;
    private final long ownershipId;
    private volatile long sourceOffset;
    private volatile long expectedInvalidationVersion;
    private volatile long cachedFingerprint;
    private volatile boolean fingerprintCached;

    private NativeReadLease(Kind kind, ByteBuffer bytes, State state, long expectedRevision,
            long length, String failure, long ownershipId, long sourceOffset,
            long expectedInvalidationVersion) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.bytes = bytes;
        this.state = state;
        this.expectedRevision = expectedRevision;
        this.length = length;
        this.failure = failure;
        this.ownershipId = ownershipId;
        this.sourceOffset = sourceOffset;
        this.expectedInvalidationVersion = expectedInvalidationVersion;
    }

    public static NativeReadLease owned(ByteBuffer source, int length) {
        return owned(source, length, IDS.incrementAndGet());
    }

    static NativeReadLease owned(ByteBuffer source, int length, long ownershipId) {
        Objects.requireNonNull(source, "source");
        if (ownershipId <= 0L || length < 0 || source.remaining() < length) {
            return unavailable("source range is shorter than the requested owned payload");
        }
        byte[] copy = new byte[length];
        ByteBuffer input = source.duplicate();
        input.limit(input.position() + length);
        input.get(copy);
        return new NativeReadLease(Kind.OWNED_COPY, ByteBuffer.wrap(copy).asReadOnlyBuffer()
                .order(ByteOrder.nativeOrder()),
                null, 0L, length, null, ownershipId, 0L, 0L);
    }

    /** Shared immutable proof for render-target metadata that has no payload bytes. */
    public static NativeReadLease emptyOwned() {
        return EMPTY_OWNED;
    }

    public static NativeReadLease readThrough(ByteBuffer source, State state, int length) {
        return readThrough(source, state, 0L, length);
    }

    /** Creates a read-through lease with an offset in the resource mapping. */
    public static NativeReadLease readThrough(ByteBuffer source, State state,
            long sourceOffset, int length) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(state, "state");
        if (sourceOffset < 0L || length < 0 || source.remaining() < length) {
            return unavailable("mapped source range is shorter than the requested lease");
        }
        // Keep one bounded read-only view of the native mapping.  The view is
        // deliberately not copied; State invalidation is the ownership proof.
        ByteBuffer view = source.duplicate();
        view.limit(view.position() + length);
        view = view.asReadOnlyBuffer().order(ByteOrder.nativeOrder());
        NativeReadLease lease = new NativeReadLease(Kind.READ_THROUGH, view, state,
                state.revision(), length, null, IDS.incrementAndGet(), sourceOffset,
                state.invalidationVersion());
        return lease;
    }

    public static NativeReadLease unavailable(String reason) {
        return new NativeReadLease(Kind.UNAVAILABLE, null, null, 0L, 0L,
                reason == null || reason.isBlank() ? "source content is unavailable" : reason,
                IDS.incrementAndGet(), 0L, 0L);
    }

    /** Returns a zero-copy sublease with the same ownership/revision proof. */
    public NativeReadLease slice(long offset, int requestedLength) {
        if (!readable() || offset < 0L || requestedLength < 0L
                || offset > length || requestedLength > length - offset) {
            return unavailable("source lease does not cover requested subrange");
        }
        ByteBuffer view = bytes.duplicate();
        view.position(view.position() + (int)offset);
        view.limit(view.position() + requestedLength);
        return new NativeReadLease(kind, view.slice().asReadOnlyBuffer().order(ByteOrder.nativeOrder()), state, expectedRevision,
                requestedLength, failure, ownershipId, Math.addExact(sourceOffset, offset),
                expectedInvalidationVersion);
    }

    public Kind kind() {
        return kind;
    }

    public long length() {
        return length;
    }

    /** Stable identity of this lease's captured range. */
    public long ownershipId() {
        return ownershipId;
    }

    public boolean readable() {
        return kind == Kind.OWNED_COPY || kind == Kind.READ_THROUGH
                && state.valid(expectedRevision, sourceOffset, length, expectedInvalidationVersion);
    }

    /**
     * Promotes exactly this lease range to immutable storage at the worker
     * package boundary.  A package may outlive the mapped ring revision, so
     * retaining the native view would make an otherwise published package
     * mutable.  The copy is deliberately limited to the lease's declared
     * range; the backing allocation and unrelated ring bytes are never copied.
     *
     * <p>The source is checked before and after the bounded copy.  If a write
     * overlaps the copy, the invalidation version changes and the operation
     * retries once; a continuously changing source fails closed.</p>
     */
    public boolean stabilizeInPlace() {
        if (kind == Kind.OWNED_COPY) return true;
        if (kind != Kind.READ_THROUGH || state == null || bytes == null) return false;
        synchronized (this) {
            if (kind == Kind.OWNED_COPY) return true;
            State sourceState = state;
            for (int attempt = 0; attempt < 2; attempt++) {
                if (!sourceState.valid(expectedRevision, sourceOffset, length, expectedInvalidationVersion)) {
                    return false;
                }
                ByteBuffer source = bytes.asReadOnlyBuffer();
                byte[] owned = new byte[source.remaining()];
                source.get(owned);
                if (!sourceState.valid(expectedRevision, sourceOffset, length, expectedInvalidationVersion)) {
                    continue;
                }
                bytes = ByteBuffer.wrap(owned).asReadOnlyBuffer().order(ByteOrder.nativeOrder());
                kind = Kind.OWNED_COPY;
                state = null;
                sourceOffset = 0L;
                expectedInvalidationVersion = 0L;
                fingerprintCached = false;
                cachedFingerprint = 0L;
                return true;
            }
            return false;
        }
    }

    /** Invalidates only this read-through lease; owned copies are immutable. */
    public void invalidate() {
        if (state != null) state.invalidateRange(sourceOffset, length);
    }

    public String failureReason() {
        if (readable()) return null;
        if (failure != null) return failure;
        return kind == Kind.READ_THROUGH ? "native source revision changed or resource closed" : "unreadable payload";
    }

    /** Returns a fresh read-only cursor; it never exposes the mutable source cursor. */
    public ByteBuffer openReadOnly() {
        if (!readable()) throw new IllegalStateException(failureReason());
        return bytes.asReadOnlyBuffer();
    }

    /**
     * Returns the lease's already read-only backing view for internal absolute reads.
     * Callers must use absolute accessors and must not change its position or limit; the public
     * cursor API above remains defensive for external consumers.
     */
    ByteBuffer internalReadOnlyBuffer() {
        if (!readable()) throw new IllegalStateException(failureReason());
        return bytes;
    }

    float readFloatAt(int offset) {
        return internalReadOnlyBuffer().getFloat(absoluteIndex(offset));
    }

    int readIntAt(int offset) {
        return internalReadOnlyBuffer().getInt(absoluteIndex(offset));
    }

    int readUnsignedShortAt(int offset) {
        return Short.toUnsignedInt(internalReadOnlyBuffer().getShort(absoluteIndex(offset)));
    }

    private int absoluteIndex(int offset) {
        if (offset < 0 || offset > length || length - offset < 0L) {
            throw new IndexOutOfBoundsException("lease-relative offset is outside the owned range");
        }
        return Math.addExact(internalReadOnlyBuffer().position(), offset);
    }

    /** Bounded content witness used by independent high-observation checks. */
    public long contentFingerprint() {
        if (!readable()) return 0L;
        if (fingerprintCached) return cachedFingerprint;
        ByteBuffer input = internalReadOnlyBuffer();
        int sample = Math.min(input.remaining(), 256);
        int start = input.position();
        long value = 0x9E3779B97F4A7C15L ^ length;
        for (int index = 0; index < sample; index++) {
            value ^= (input.get(start + index) & 0xffL) + index * 0xBF58476D1CE4E5B9L;
            value = Long.rotateLeft(value, 13) * 0x94D049BB133111EBL;
        }
        value = value == 0L ? 1L : value;
        // A read-through lease is immutable for the duration of its captured
        // revision.  The readable() check above still invalidates the witness
        // after a later write/close; caching the bounded prefix while valid
        // avoids rescanning the same 256 bytes for every binding in a package.
        cachedFingerprint = value;
        fingerprintCached = true;
        return value;
    }

    /**
     * Full-content witness used only by the high-observation reverse audit.
     * Ordinary capture keeps the bounded prefix fingerprint above so it never
     * turns a dynamic upload into a second full scan on the render thread.
     */
    public long fullContentFingerprint() {
        if (!readable()) return 0L;
        ByteBuffer input = bytes.asReadOnlyBuffer();
        long value = 0xD6E8FEB86659FD93L ^ length;
        while (input.hasRemaining()) {
            value ^= (input.get() & 0xffL) + value * 0x9E3779B97F4A7C15L;
            value = Long.rotateLeft(value, 11) * 0xBF58476D1CE4E5B9L;
        }
        return value == 0L ? 1L : value;
    }

}
