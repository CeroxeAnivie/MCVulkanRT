package top.ceroxe.mcvulkanrt.semantic;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Thread-bound view over bytes owned by the active source callback.
 *
 * <p>Closing the window severs the only reference to the source buffer. Every
 * operation validates both thread affinity and lifetime, so delayed access is
 * a deterministic integrity failure rather than a race with source reuse.</p>
 */
public final class BorrowedByteWindow implements AutoCloseable {
    private final Thread owner;
    private ByteBuffer source;

    private BorrowedByteWindow(ByteBuffer source) {
        this.owner = Thread.currentThread();
        this.source = source.slice().asReadOnlyBuffer();
    }

    public static BorrowedByteWindow open(ByteBuffer source) {
        return new BorrowedByteWindow(Objects.requireNonNull(source, "source"));
    }

    public int length() {
        return checkedSource().remaining();
    }

    public byte get(int index) {
        ByteBuffer data = checkedSource();
        if (index < 0 || index >= data.remaining()) throw new IndexOutOfBoundsException(index);
        return data.get(data.position() + index);
    }

    boolean contentEquals(int sourceOffset, byte[] target, int targetOffset, int length) {
        ByteBuffer data = checkedRange(sourceOffset, target, targetOffset, length);
        int absoluteSource = data.position() + sourceOffset;
        for (int i = 0; i < length; ++i) {
            if (data.get(absoluteSource + i) != target[targetOffset + i]) return false;
        }
        return true;
    }

    /** Copies bytes while the borrowing callback is still active. */
    public void copyTo(int sourceOffset, byte[] target, int targetOffset, int length) {
        ByteBuffer data = checkedRange(sourceOffset, target, targetOffset, length);
        data.get(data.position() + sourceOffset, target, targetOffset, length);
    }

    /**
     * Copies the complete borrowed window into a destination buffer in one bulk operation.
     *
     * <p>The old byte-at-a-time path revalidated the window for every byte and forced the
     * projection layer to allocate a temporary heap/direct buffer for each upload.  This overload
     * keeps the lifetime and thread checks at the boundary, then lets {@link ByteBuffer} perform
     * the bulk copy.  The destination is advanced by exactly {@link #length()} bytes.</p>
     */
    public void copyTo(ByteBuffer target) {
        Objects.requireNonNull(target, "target");
        ByteBuffer data = checkedSource();
        if (target.remaining() < data.remaining()) {
            throw new IndexOutOfBoundsException("Destination buffer is smaller than the borrowed window");
        }
        target.put(data.duplicate());
    }

    /**
     * Transfers the current callback view to the bounded semantic ingress without copying it.
     * The caller must not use this window after transfer; {@link #close()} becomes a no-op for
     * the transferred window.  This is the only supported way for a borrowed payload to cross
     * into the worker-owned reducer.
     */
    public BorrowedPayloadLease transferToWorker() {
        ByteBuffer data = checkedSource();
        source = null;
        return BorrowedPayloadLease.transfer(data);
    }

    @Override
    public void close() {
        requireOwner();
        source = null;
    }

    private ByteBuffer checkedRange(int sourceOffset, byte[] target, int targetOffset, int length) {
        Objects.requireNonNull(target, "target");
        ByteBuffer data = checkedSource();
        if (sourceOffset < 0 || targetOffset < 0 || length < 0
                || sourceOffset > data.remaining() - length || targetOffset > target.length - length) {
            throw new IndexOutOfBoundsException("Borrowed byte range is out of bounds");
        }
        return data;
    }

    private ByteBuffer checkedSource() {
        requireOwner();
        if (source == null) throw new IllegalStateException("Borrowed byte window is closed");
        return source;
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("Borrowed byte window crossed threads");
        }
    }
}
