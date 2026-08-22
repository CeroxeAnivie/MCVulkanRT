package top.ceroxe.mcvulkanrt.renderer;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded latest-only executor for expensive renderer work. */
final class RendererApiExecutionWorker implements AutoCloseable {
    record Work(top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage frame) {
        Work {
            Objects.requireNonNull(frame, "frame");
        }
    }

    enum State {
        COMPLETED,
        WAITING_RESOURCE,
        WAITING_TRACE,
        WAITING_COMPOSITION,
        FAILED
    }

    record Continuation(Work work, RendererApiFrameProvider.PreparedFrame prepared,
            top.ceroxe.rt.renderer.api.CommandExecutionEvidence trace,
            top.ceroxe.rt.renderer.api.FrameCompositionRequest compositionRequest) {
        Continuation {
            Objects.requireNonNull(work, "work");
        }
    }

    record Result(State state, Work work, Continuation continuation,
            top.ceroxe.rt.renderer.api.FrameCompositionEvidence composition, String failure) {
        Result {
            Objects.requireNonNull(work, "work");
            Objects.requireNonNull(state, "state");
            if (state == State.COMPLETED) {
                Objects.requireNonNull(continuation, "continuation");
                Objects.requireNonNull(continuation.prepared(), "completed result prepared frame");
                Objects.requireNonNull(composition, "composition");
            } else if (state == State.WAITING_RESOURCE || state == State.WAITING_TRACE
                    || state == State.WAITING_COMPOSITION) {
                Objects.requireNonNull(continuation, "continuation");
            } else if (state == State.FAILED) {
                Objects.requireNonNull(failure, "failure");
            }
        }

        static Result failure(Work work, String reason) {
            return new Result(State.FAILED, work, null, null, Objects.requireNonNull(reason, "reason"));
        }
    }

    @FunctionalInterface
    interface Processor {
        Result process(Work work);
    }

    private final AtomicReference<Work> latest = new AtomicReference<>();
    private final AtomicReference<Result> completed = new AtomicReference<>();
    private final Object monitor = new Object();
    private final Processor processor;
    private final Thread thread;
    private final AtomicReference<Work> inFlight = new AtomicReference<>();
    private volatile boolean closed;

    RendererApiExecutionWorker(Processor processor) {
        this.processor = Objects.requireNonNull(processor, "processor");
        thread = new Thread(this::run, "MCVulkanRT-RendererWorker");
        thread.setDaemon(true);
        thread.start();
    }

    void offer(Work work) {
        if (closed) throw new IllegalStateException("renderer worker is closed");
        Work checked = Objects.requireNonNull(work, "work");
        Work replaced = latest.getAndSet(checked);
        if (replaced != null) closePackage(replaced.frame());
        synchronized (monitor) {
            monitor.notifyAll();
        }
    }

    Result completed() {
        return completed.get();
    }

    /**
     * Requeues a retryable phase without allowing a second frame to bypass it.  A waiting result
     * is an ownership-bearing state, not a failure: its Work remains the only admissible item
     * until the render thread observes the next authoritative GPU/host heartbeat.
     */
    boolean resume(Result result) {
        Objects.requireNonNull(result, "result");
        if (result.state() != State.WAITING_RESOURCE && result.state() != State.WAITING_TRACE
                && result.state() != State.WAITING_COMPOSITION) {
            throw new IllegalArgumentException("only waiting renderer results can be resumed");
        }
        if (!completed.compareAndSet(result, null)) return false;
        if (closed) {
            completed.compareAndSet(null, result);
            return false;
        }
        if (!latest.compareAndSet(null, result.work())) {
            completed.compareAndSet(null, result);
            return false;
        }
        synchronized (monitor) {
            monitor.notifyAll();
        }
        return true;
    }

    boolean canAcceptFrame() {
        return !closed && latest.get() == null && inFlight.get() == null && completed.get() == null;
    }

    int queueDepth() {
        int depth = 0;
        if (latest.get() != null) ++depth;
        if (inFlight.get() != null) ++depth;
        if (completed.get() != null) ++depth;
        return depth;
    }

    void acknowledgeCompleted(Result result) {
        if (!completed.compareAndSet(Objects.requireNonNull(result, "result"), null)) {
            throw new IllegalStateException("renderer completion changed before acknowledgement");
        }
        closePackage(result.work().frame());
        synchronized (monitor) {
            monitor.notifyAll();
        }
    }

    private void run() {
        while (!closed) {
            Work work = latest.getAndSet(null);
            if (work == null || completed.get() != null) {
                synchronized (monitor) {
                    if (!closed && (latest.get() == null || completed.get() != null)) {
                        try {
                            monitor.wait(50L);
                        } catch (InterruptedException interrupted) {
                            if (closed) return;
                            Thread.currentThread().interrupt();
                        }
                    }
                }
                continue;
            }
            inFlight.set(work);
            Result result;
            try {
                result = Objects.requireNonNull(processor.process(work), "renderer worker result");
            } catch (RuntimeException failure) {
                result = Result.failure(work, "renderer worker failed: " + failure);
            } finally {
                inFlight.compareAndSet(work, null);
            }
            completed.set(result);
        }
    }

    @Override
    public void close() {
        closed = true;
        Work pending = latest.getAndSet(null);
        synchronized (monitor) {
            monitor.notifyAll();
        }
        thread.interrupt();
        if (Thread.currentThread() != thread) {
            try {
                thread.join(2_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (pending != null) closePackage(pending.frame());
        Work running = inFlight.getAndSet(null);
        if (running != null) closePackage(running.frame());
        Result finished = completed.getAndSet(null);
        if (finished != null) closePackage(finished.work().frame());
    }

    private static void closePackage(top.ceroxe.mcvulkanrt.semantic.SemanticFramePackage frame) {
        if (frame == null) return;
        try {
            frame.close();
        } catch (Exception failure) {
            throw new IllegalStateException("renderer frame package close failed", failure);
        }
    }
}
