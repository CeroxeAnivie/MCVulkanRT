package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;

/** Fixed MPSC transport for terminal worker failures and exact resync coordinates. */
public final class McSectionCompileFailureMailbox {
    private final Thread ownerThread;
    private final int capacity;
    private final ArrayBlockingQueue<McSectionCompileFailure> queue;
    private final Object overflowLock = new Object();
    private long dropped;
    private int droppedCauseMask;

    public McSectionCompileFailureMailbox(Thread ownerThread, int capacity) {
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        if (capacity <= 0) {
            throw new IllegalArgumentException("failure mailbox capacity must be positive");
        }
        this.capacity = capacity;
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    public boolean offer(McSectionCompileFailure failure) {
        McSectionCompileFailure checked = Objects.requireNonNull(failure, "failure");
        if (queue.offer(checked)) {
            return true;
        }
        // Count and cause form one recovery fact. A lock is acceptable only on the already-failed
        // overflow path and prevents the owner from observing one half of that fact.
        synchronized (overflowLock) {
            if (dropped != Long.MAX_VALUE) {
                dropped++;
            }
            droppedCauseMask |= checked.kind().resyncCause().bit();
        }
        return false;
    }

    public McSectionCompileFailure poll() {
        requireOwnerThread();
        return queue.poll();
    }

    public McSectionCompileFailureOverflow consumeOverflow() {
        requireOwnerThread();
        synchronized (overflowLock) {
            if (dropped == 0L) {
                return null;
            }
            McSectionCompileFailureOverflow overflow =
                    new McSectionCompileFailureOverflow(dropped, droppedCauseMask, capacity);
            dropped = 0L;
            droppedCauseMask = 0;
            return overflow;
        }
    }

    public int size() {
        return queue.size();
    }

    public int capacity() {
        return capacity;
    }

    private void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("compile-failure mailbox drained from non-owner thread");
        }
    }

}
