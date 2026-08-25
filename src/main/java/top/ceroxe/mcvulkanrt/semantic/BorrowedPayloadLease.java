package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Explicit transfer of a callback payload to the ordered semantic worker.
 *
 * <p>The source callback has already validated the range.  Transferring this lease moves the
 * semantic reader, rather than allocating a second byte array on the producer thread.  The
 * worker owns the lease until the ingress chunk is recycled; all reads are bounds checked and
 * the lease is closed on every normal and exceptional chunk path.</p>
 *
 * <p>This type is deliberately separate from {@link BorrowedByteWindow}: a window is confined to
 * the callback thread, while a lease is the one explicit ownership handoff used by the bounded
 * ingress.  Callers must only transfer a source whose native API lifetime remains valid through
 * the enclosing submission lease.  Mapped sources already satisfy this contract; a source that
 * cannot satisfy it must remain on the synchronous promotion path.</p>
 */
public final class BorrowedPayloadLease implements AutoCloseable {
    /**
     * The lease owns an immutable Java payload, never a native ByteBuffer pointer.  A borrowed
     * callback may return and free its native storage immediately after transfer; retaining that
     * pointer until the worker runs was the source of the jlong_disjoint_arraycopy crash.  The
     * single bounded promotion copy happens at the callback boundary and is the only copy needed
     * before the worker can publish immutable semantic bytes.
     */
    private byte[] payload;

    private BorrowedPayloadLease(ByteBuffer source) {
        ByteBuffer view = Objects.requireNonNull(source, "source").slice();
        byte[] owned = new byte[view.remaining()];
        view.get(owned);
        this.payload = owned;
    }

    /** Transfers the callback-owned view without copying its bytes. */
    static BorrowedPayloadLease transfer(ByteBuffer source) {
        return new BorrowedPayloadLease(Objects.requireNonNull(source, "source"));
    }

    /** Returns a read-only duplicate for one worker operation. */
    public ByteBuffer duplicate() {
        byte[] value = payload;
        if (value == null) throw new IllegalStateException("borrowed payload lease is closed");
        return ByteBuffer.wrap(value).asReadOnlyBuffer();
    }

    public int length() {
        return duplicate().remaining();
    }

    /** Opens a worker-local view for an existing semantic reducer callback. */
    public BorrowedByteWindow openWindow() {
        return BorrowedByteWindow.open(duplicate());
    }

    /** Materializes bytes only on the worker when an immutable package event requires them. */
    public byte[] copyToArray() {
        byte[] value = payload;
        if (value == null) throw new IllegalStateException("borrowed payload lease is closed");
        // The ingress slot takes ownership of this immutable array.  Do not clone it here: doing
        // so would reintroduce the second payload copy this lease was designed to eliminate.
        return value;
    }

    @Override
    public void close() {
        payload = null;
    }
}
