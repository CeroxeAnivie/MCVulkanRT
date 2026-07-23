package top.ceroxe.mcvulkanrt.minecraft.terrain.compile;

import top.ceroxe.mcvulkanrt.minecraft.diagnostics.McBridgeClock;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McSectionCompileRequest;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotCompilation;
import top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot.McSectionSnapshotSource;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletion;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompletionOffer;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Fixed-parallelism worker owner. It compiles one already-admitted source and reports a terminal
 * success or failure without touching the world ledger, resync owner, Mixins, or renderer ingress.
 */
public final class McSectionCompileExecutor implements AutoCloseable {
    private final Thread ownerThread;
    private final int parallelism;
    private final McSectionSnapshotCompiler compiler;
    private final McSectionCompileCompletionSink completionSink;
    private final McSectionCompileFailureReporter failureReporter;
    private final LongSupplier nanoTime;
    private final ThreadPoolExecutor workers;
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicBoolean closed = new AtomicBoolean();

    public McSectionCompileExecutor(
            Thread ownerThread,
            int parallelism,
            McSectionSnapshotCompiler compiler,
            McSectionCompileCompletionSink completionSink,
            McSectionCompileFailureMailbox failureMailbox
    ) {
        this(
                ownerThread,
                parallelism,
                compiler,
                completionSink,
                failureMailbox,
                McBridgeClock::nowNanos,
                Thread.ofPlatform().daemon(true).name("mcvulkanrt-mc-compile-", 0).factory()
        );
    }

    McSectionCompileExecutor(
            Thread ownerThread,
            int parallelism,
            McSectionSnapshotCompiler compiler,
            McSectionCompileCompletionSink completionSink,
            McSectionCompileFailureMailbox failureMailbox,
            LongSupplier nanoTime,
            ThreadFactory threadFactory
    ) {
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        if (parallelism <= 0) {
            throw new IllegalArgumentException("compile parallelism must be positive");
        }
        this.parallelism = parallelism;
        this.compiler = Objects.requireNonNull(compiler, "compiler");
        this.completionSink = Objects.requireNonNull(completionSink, "completionSink");
        this.failureReporter = new McSectionCompileFailureReporter(failureMailbox);
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        workers = new ThreadPoolExecutor(
                parallelism,
                parallelism,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(parallelism),
                Objects.requireNonNull(threadFactory, "threadFactory"),
                new ThreadPoolExecutor.AbortPolicy()
        );
        workers.prestartAllCoreThreads();
    }

    public McSectionCompileSubmission trySubmit(
            McSectionCompileRequest<McSectionSnapshotSource> request
    ) {
        requireOwnerThread();
        McSectionCompileRequest<McSectionSnapshotSource> checked =
                Objects.requireNonNull(request, "request");
        if (closed.get()) {
            return McSectionCompileSubmission.SHUTDOWN;
        }
        if (!reserveSlot()) {
            return McSectionCompileSubmission.SATURATED;
        }
        try {
            workers.execute(() -> compile(checked));
            return McSectionCompileSubmission.ACCEPTED;
        } catch (RejectedExecutionException rejected) {
            inFlight.decrementAndGet();
            if (closed.get()) {
                return McSectionCompileSubmission.SHUTDOWN;
            }
            throw new IllegalStateException("reserved compile slot was rejected", rejected);
        }
    }

    public int inFlightCount() {
        return inFlight.get();
    }

    public int parallelism() {
        return parallelism;
    }

    /** Snapshot used only by the single owner to avoid destructive backlog polling when full. */
    public int availableSubmissionSlots() {
        requireOwnerThread();
        if (closed.get()) {
            return 0;
        }
        return Math.max(0, parallelism - inFlight.get());
    }

    public boolean isShutdown() {
        requireOwnerThread();
        return closed.get();
    }

    @Override
    public void close() {
        requireOwnerThread();
        if (closed.compareAndSet(false, true)) {
            // Already accepted work owns immutable CFR sources and is allowed to finish. Its ticket
            // will be rejected normally if a world/resource transition made it stale meanwhile.
            workers.shutdown();
        }
    }

    private void compile(McSectionCompileRequest<McSectionSnapshotSource> request) {
        try {
            McSectionSnapshotCompilation payload;
            long completedNanos;
            try {
                payload = Objects.requireNonNull(
                        compiler.compile(request.source()), "section compiler result"
                );
                completedNanos = checkedNanoTime();
            } catch (RuntimeException | LinkageError failure) {
                failureReporter.report(McSectionCompileFailure.extraction(
                        request.ticket(), failure, failureTimestamp(request)
                ));
                return;
            }
            McCompileCompletion<McSectionSnapshotCompilation> completion =
                    new McCompileCompletion<>(request.ticket(), payload, completedNanos);
            try {
                McCompletionOffer offer = Objects.requireNonNull(
                        completionSink.offer(completion), "completion sink result"
                );
                if (offer == McCompletionOffer.RESYNC_REQUIRED) {
                    failureReporter.report(McSectionCompileFailure.mailboxOverflow(
                            request.ticket(), completedNanos
                    ));
                }
            } catch (RuntimeException | LinkageError failure) {
                failureReporter.report(McSectionCompileFailure.reporting(
                        request.ticket(),
                        McSectionCompileFailureKind.COMPLETION_SINK_FAILED,
                        failure,
                        completedNanos
                ));
            }
        } finally {
            int remaining = inFlight.decrementAndGet();
            if (remaining < 0) {
                throw new IllegalStateException("compile in-flight ownership underflow");
            }
        }
    }

    private boolean reserveSlot() {
        while (true) {
            int current = inFlight.get();
            if (current >= parallelism) {
                return false;
            }
            if (inFlight.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private long checkedNanoTime() {
        long value = nanoTime.getAsLong();
        if (value < 0L) {
            throw new IllegalStateException("compile clock returned a negative timestamp");
        }
        return value;
    }

    private long failureTimestamp(McSectionCompileRequest<?> request) {
        try {
            return checkedNanoTime();
        } catch (RuntimeException | LinkageError clockFailure) {
            // Ticket time is already validated and uses the same bridge clock domain. Retaining a
            // recoverable worker failure is more important than recursively failing its timestamp.
            return request.ticket().requestedNanos();
        }
    }

    private void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("section compile executor accessed from non-owner thread");
        }
    }
}
