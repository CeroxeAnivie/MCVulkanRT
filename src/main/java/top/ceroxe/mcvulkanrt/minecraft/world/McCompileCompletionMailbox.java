package top.ceroxe.mcvulkanrt.minecraft.world;

import top.ceroxe.mcvulkanrt.minecraft.diagnostics.McBridgeJfr;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fixed-memory MPSC transport from compilation workers to the client-thread authority owner.
 *
 * <p>Workers may only enqueue immutable completions. They cannot access {@link McWorldLedger},
 * publish renderer state, or wait for capacity. When the fixed array is full the completion is
 * rejected and a durable overflow count is raised; the owner must recover from authoritative
 * Minecraft state instead of pretending the dropped optimization succeeded.</p>
 */
public final class McCompileCompletionMailbox<P> {
    private final Thread ownerThread;
    private final int capacity;
    private final ArrayBlockingQueue<McCompileCompletion<P>> queue;
    private final AtomicLong droppedCompletions = new AtomicLong();

    public McCompileCompletionMailbox(Thread ownerThread, int capacity) {
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        if (capacity <= 0) {
            throw new IllegalArgumentException("mailbox capacity must be positive");
        }
        this.capacity = capacity;
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    /** Never blocks a Minecraft compilation worker. */
    public McCompletionOffer offer(McCompileCompletion<P> completion) {
        McCompileCompletion<P> checked = Objects.requireNonNull(completion, "completion");
        if (queue.offer(checked)) {
            return McCompletionOffer.ENQUEUED;
        }
        long dropped = incrementSaturated(droppedCompletions);
        McBridgeJfr.recordMailboxOverflow(checked.ticket(), capacity, dropped);
        return McCompletionOffer.RESYNC_REQUIRED;
    }

    /**
     * Removes one completion for owner-side validation.
     *
     * <p>Returning one value instead of invoking a callback keeps exception ownership explicit:
     * the future coordinator decides when payload staging and ledger admission become durable.</p>
     */
    public McCompileCompletion<P> poll() {
        requireOwnerThread();
        return queue.poll();
    }

    /**
     * Atomically consumes the dropped-work count observed so far.
     *
     * <p>A producer racing after {@code getAndSet} remains visible to the next call, so an overflow
     * signal cannot be cleared without either this observation or a later one reporting it.</p>
     */
    public McMailboxOverflow consumeOverflow(long observedNanos) {
        requireOwnerThread();
        if (observedNanos < 0L) {
            throw new IllegalArgumentException("overflow timestamp must not be negative");
        }
        long dropped = droppedCompletions.getAndSet(0L);
        return dropped == 0L ? null : new McMailboxOverflow(dropped, capacity, observedNanos);
    }

    public int size() {
        return queue.size();
    }

    public int capacity() {
        return capacity;
    }

    public boolean resyncRequired() {
        return droppedCompletions.get() != 0L;
    }

    private void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException(
                    "compile-completion mailbox drained from non-owner thread: "
                            + Thread.currentThread().getName()
            );
        }
    }

    private static long incrementSaturated(AtomicLong counter) {
        while (true) {
            long current = counter.get();
            if (current == Long.MAX_VALUE || counter.compareAndSet(current, current + 1L)) {
                return current == Long.MAX_VALUE ? Long.MAX_VALUE : current + 1L;
            }
        }
    }
}
