package top.ceroxe.mcvulkanrt.terrain;

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** Limits executor submissions without moving individual sections out of the priority queue. */
public final class ChunkBuildDispatch<B> {
    private final Executor executor;
    private final Supplier<B> acquire;
    private final Consumer<B> release;
    private final Consumer<B> buildNext;
    private final BooleanSupplier open;
    private final IntSupplier queued;
    private final IntSupplier freeBuffers;
    private final IntSupplier workerLimit;
    private final Runnable worker = this::runWorker;
    private int outstanding;
    private int submitted;

    public ChunkBuildDispatch(Executor executor, Supplier<B> acquire, Consumer<B> release, Consumer<B> buildNext,
                              BooleanSupplier open, IntSupplier queued, IntSupplier freeBuffers, IntSupplier workerLimit) {
        this.executor = executor;
        this.acquire = acquire;
        this.release = release;
        this.buildNext = buildNext;
        this.open = open;
        this.queued = queued;
        this.freeBuffers = freeBuffers;
        this.workerLimit = workerLimit;
    }

    public synchronized void request() {
        if (!open.getAsBoolean()) return;
        int configured = workerLimit.getAsInt();
        int capacity = configured == 0 ? Integer.MAX_VALUE : configured;
        int slots = Math.min(capacity - outstanding, freeBuffers.getAsInt() - submitted);
        if (slots <= 0) return;
        int count = Math.min(slots, queued.getAsInt() - submitted);
        for (int i = 0; i < count; i++) {
            outstanding++;
            submitted++;
            try {
                executor.execute(worker);
            } catch (RuntimeException failure) {
                outstanding--;
                submitted--;
                throw failure;
            }
        }
    }

    private void runWorker() {
        B buffer;
        synchronized (this) {
            submitted--;
            int configured = workerLimit.getAsInt();
            // A lower limit drains prior reservations instead of cancelling any running build.
            buffer = open.getAsBoolean() && (configured == 0 || outstanding <= configured)
                    ? acquire.get() : null;
            if (buffer == null) outstanding--;
        }
        try {
            if (buffer != null) buildNext.accept(buffer);
        } finally {
            if (buffer != null) {
                synchronized (this) {
                    outstanding--;
                    release.accept(buffer);
                }
            }
            request();
        }
    }
}
