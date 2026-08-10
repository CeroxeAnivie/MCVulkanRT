package top.ceroxe.mcvulkanrt.integration.asset;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded coalescing G7 worker owner. Accepted snapshots are always closed exactly once. */
public final class RtAssetCompiler implements AutoCloseable {
    // Matches the production G5 pool so lightweight EMPTY completions cannot strand leases at a
    // narrower downstream boundary. Heavy geometry remains bounded by two workers and byte caps.
    public static final int DEFAULT_TASK_CAPACITY = 128;
    public static final int DEFAULT_WORKERS = 2;
    public static final long DEFAULT_RESULT_BYTE_CAPACITY = 64L * 1024L * 1024L;
    public static final long DEFAULT_PER_RESULT_BYTE_CAPACITY = 32L * 1024L * 1024L;

    private static final byte FREE = 0;
    private static final byte PENDING = 1;
    private static final byte BUILDING = 2;
    private static final byte COMPLETED = 3;

    private final Object lock = new Object();
    private final RtAssetBuildValidity validity;
    private final RtSectionAssetIdLedger ids;
    private final Slot[] slots;
    private final int[] freeStack;
    private int freeSize;
    private final Long2ObjectOpenHashMap<Slot> pendingBySection;
    private final ArrayBlockingQueue<Slot> ready;
    private final ArrayBlockingQueue<Slot> completed;
    private final Thread[] workers;
    private final long resultByteCapacity;
    private final long perResultByteCapacity;
    private final long completionOwnerThreadId;
    private final AtomicLong reservedResultBytes = new AtomicLong();
    private final AtomicLong nextResultLease = new AtomicLong();
    private final RtAssetBuildHistogram latency = new RtAssetBuildHistogram();
    private final RtAssetBuildTrace trace = new RtAssetBuildTrace(RtAssetBuildTrace.DEFAULT_CAPACITY);
    private final long[] statusCounts = new long[RtAssetBuildStatus.values().length];

    private long submissions;
    private long accepted;
    private long coalesced;
    private long backpressure;
    private long started;
    private long built;
    private long empty;
    private long stale;
    private long blocked;
    private long failures;
    private long completionsPolled;
    private long resultsReleased;
    private long duplicateResultReleases;
    private int buildingCount;
    private int activeResultLeases;
    private int maximumActiveResultLeases;
    private long maximumReservedResultBytes;
    private volatile boolean closed;
    private boolean gateFailed;

    public RtAssetCompiler(RtAssetBuildValidity validity) {
        this(validity, DEFAULT_TASK_CAPACITY, DEFAULT_WORKERS,
                RtSectionAssetIdLedger.DEFAULT_CAPACITY,
                DEFAULT_RESULT_BYTE_CAPACITY, DEFAULT_PER_RESULT_BYTE_CAPACITY);
    }

    /** Allocation-free downstream readiness observation; detailed counters remain snapshot-only. */
    public boolean gateFailed() {
        synchronized (lock) {
            return gateFailed;
        }
    }

    public RtAssetCompiler(
            RtAssetBuildValidity validity,
            int taskCapacity,
            int workerCount,
            int idCapacity,
            long resultByteCapacity,
            long perResultByteCapacity
    ) {
        this(
                validity, taskCapacity, workerCount, idCapacity,
                resultByteCapacity, perResultByteCapacity, Thread.ofPlatform().factory()
        );
    }

    RtAssetCompiler(
            RtAssetBuildValidity validity,
            int taskCapacity,
            int workerCount,
            int idCapacity,
            long resultByteCapacity,
            long perResultByteCapacity,
            ThreadFactory workerFactory
    ) {
        this.validity = Objects.requireNonNull(validity, "validity");
        Objects.requireNonNull(workerFactory, "workerFactory");
        if (taskCapacity <= 0 || taskCapacity > 256 || workerCount <= 0
                || workerCount > taskCapacity || resultByteCapacity <= 0L
                || perResultByteCapacity <= 0L || perResultByteCapacity > resultByteCapacity) {
            throw new IllegalArgumentException("G7 capacities are outside their fixed bounds");
        }
        this.ids = new RtSectionAssetIdLedger(idCapacity);
        this.resultByteCapacity = resultByteCapacity;
        this.perResultByteCapacity = perResultByteCapacity;
        completionOwnerThreadId = Thread.currentThread().threadId();
        slots = new Slot[taskCapacity];
        freeStack = new int[taskCapacity];
        pendingBySection = new Long2ObjectOpenHashMap<>(taskCapacity * 2);
        ready = new ArrayBlockingQueue<>(taskCapacity);
        completed = new ArrayBlockingQueue<>(taskCapacity);
        for (int index = 0; index < taskCapacity; index++) {
            slots[index] = new Slot(index);
            freeStack[freeSize++] = index;
        }
        workers = new Thread[workerCount];
        for (int index = 0; index < workerCount; index++) {
            Thread worker = Objects.requireNonNull(
                    workerFactory.newThread(this::workerLoop), "workerFactory result"
            );
            if (worker.getState() != Thread.State.NEW) {
                throw new IllegalArgumentException("G7 worker factory must return an unstarted thread");
            }
            worker.setName("MCVulkanRT-G7-" + index);
            worker.setDaemon(true);
            worker.start();
            workers[index] = worker;
        }
    }

    /** On ACCEPTED/COALESCED ownership transfers to this compiler; otherwise it stays with caller. */
    public RtAssetSubmissionStatus submit(RtSectionSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        RtSnapshotTaskStamp stamp;
        try {
            stamp = snapshot.stamp();
        } catch (IllegalStateException closedSnapshot) {
            return RtAssetSubmissionStatus.INVALID_INPUT;
        }
        if (stamp.kind() != RtAuthorityRecordKind.SECTION) return RtAssetSubmissionStatus.INVALID_INPUT;
        RtSectionSnapshot superseded = null;
        synchronized (lock) {
            submissions++;
            if (closed) return RtAssetSubmissionStatus.CLOSED;
            Slot existing = pendingBySection.get(stamp.key());
            if (existing != null && existing.state == PENDING) {
                superseded = existing.snapshot;
                existing.snapshot = snapshot;
                existing.stamp = stamp;
                coalesced++;
            } else {
                if (freeSize == 0) {
                    backpressure++;
                    return RtAssetSubmissionStatus.BACKPRESSURE;
                }
                Slot slot = slots[freeStack[--freeSize]];
                slot.state = PENDING;
                slot.snapshot = snapshot;
                slot.stamp = stamp;
                pendingBySection.put(stamp.key(), slot);
                if (!ready.offer(slot)) throw new IllegalStateException("ready queue diverged from slot capacity");
                accepted++;
            }
        }
        if (superseded != null) superseded.close();
        return superseded == null ? RtAssetSubmissionStatus.ACCEPTED : RtAssetSubmissionStatus.COALESCED;
    }

    public RtAssetBuildCompletion pollCompletion() {
        requireCompletionOwnerThread();
        Slot slot = completed.poll();
        if (slot == null) return null;
        RtAssetBuildCompletion completion;
        synchronized (lock) {
            if (slot.state != COMPLETED || slot.completion == null) {
                throw new IllegalStateException("completion queue referenced a non-completed slot");
            }
            completion = slot.completion;
            slot.completion = null;
            slot.stamp = null;
            slot.state = FREE;
            freeStack[freeSize++] = slot.index;
            completionsPolled++;
        }
        boolean validationFailed = false;
        boolean current = false;
        try {
            current = validity.isCurrent(completion.stamp());
        } catch (Throwable failure) {
            validationFailed = true;
        }
        RtAssetBuildResult result = completion.result();
        if (!current || result != null && !result.publish()) {
            if (result != null && result.isOpen()) result.discardUnpublished();
            completion = new RtAssetBuildCompletion(
                    validationFailed ? RtAssetBuildStatus.FAILURE : RtAssetBuildStatus.STALE,
                    completion.stamp(), null, completion.durationNanos(), 0L
            );
        }
        synchronized (lock) {
            record(completion.status());
            trace.record(completion);
        }
        return completion;
    }

    public boolean retire(long sectionKey, long levelEpoch, long recordGeneration) {
        return ids.retire(sectionKey, levelEpoch, recordGeneration);
    }

    /** Allocation-free owner-thread predicate used to bypass never-published empty Sections. */
    public boolean hasPublishedIdentity(
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        return ids.hasPublishedIdentity(sectionKey, levelEpoch, recordGeneration);
    }

    /**
     * Exposes only the exact immutable identity needed by G8 retirement.
     * A busy result means a worker/result lease still owns the generation and must drain first.
     */
    public RtAssetRetirementLookup retirement(
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        return ids.retirement(sectionKey, levelEpoch, recordGeneration);
    }

    /** Exact owner-thread eviction guard; published results are tracked by the G8 owner. */
    public boolean hasWorkFor(
            long sectionKey,
            long levelEpoch,
            long recordGeneration
    ) {
        synchronized (lock) {
            for (Slot slot : slots) {
                RtSnapshotTaskStamp stamp = slot.stamp;
                if (slot.state != FREE && stamp != null && stamp.key() == sectionKey
                        && stamp.levelEpoch() == levelEpoch
                        && stamp.recordGeneration() == recordGeneration) return true;
            }
            return false;
        }
    }

    /** Retires only identities from worlds older than the accepted reset's retained epoch. */
    public int retireOtherLevelEpochs(long retainedLevelEpoch) {
        return ids.retireOtherLevelEpochs(retainedLevelEpoch);
    }

    public RtAssetCompilerSnapshot snapshot() {
        synchronized (lock) {
            return new RtAssetCompilerSnapshot(
                    submissions, accepted, coalesced, backpressure, started, built, empty,
                    stale, blocked,
                    statusCounts[RtAssetBuildStatus.BLOCKED_RESOURCE_GENERATION.ordinal()],
                    statusCounts[RtAssetBuildStatus.BLOCKED_FLUID_ASSETS.ordinal()],
                    statusCounts[RtAssetBuildStatus.BLOCKED_AMBIENT_OCCLUSION.ordinal()],
                    statusCounts[RtAssetBuildStatus.BLOCKED_ANIMATION_CLOCK.ordinal()],
                    statusCounts[RtAssetBuildStatus.BLOCKED_ORIGIN_PRECISION.ordinal()],
                    failures, completionsPolled, resultsReleased,
                    duplicateResultReleases, pendingBySection.size(), buildingCount,
                    completed.size(), activeResultLeases, maximumActiveResultLeases,
                    ids.size(), ids.capacity(), ids.primitivePayloadBytes(),
                    reservedResultBytes.getAcquire(), maximumReservedResultBytes,
                    resultByteCapacity, latency.p95UpperBound(), latency.maximum(),
                    latency.secondMaximum(), trace.nextSequence(), trace.overwritten(),
                    closed, gateFailed
            );
        }
    }

    public long statusCount(RtAssetBuildStatus status) {
        Objects.requireNonNull(status, "status");
        synchronized (lock) {
            return statusCounts[status.ordinal()];
        }
    }

    public RtAssetBuildTraceEntry traceEntry(long sequence) {
        synchronized (lock) {
            return trace.entry(sequence);
        }
    }

    @Override
    public void close() {
        requireCompletionOwnerThread();
        closeInternal(true);
    }

    /**
     * Stops the bounded worker lane from a JVM shutdown hook without pretending that the hook
     * owns completion validation. Runtime polling and publication remain owner-thread-only; this
     * path only closes caller-owned pending snapshots and discards completions that were never
     * exposed to the owner. Any work that cannot be proven stopped remains visible as gate debt.
     */
    public void closeFromShutdownHook() {
        closeInternal(false);
    }

    private void closeInternal(boolean ownerThread) {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            for (Slot slot : slots) {
                if (slot.state == PENDING && slot.snapshot != null) {
                    slot.snapshot.close();
                    slot.snapshot = null;
                    slot.stamp = null;
                    slot.state = FREE;
                }
            }
            pendingBySection.clear();
            ready.clear();
        }
        for (Thread worker : workers) worker.interrupt();
        boolean workersStopped = true;
        for (Thread worker : workers) {
            try {
                worker.join(10_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                synchronized (lock) {
                    gateFailed = true;
                }
                workersStopped = false;
                break;
            }
            if (worker.isAlive()) {
                synchronized (lock) {
                    gateFailed = true;
                }
                workersStopped = false;
            }
        }
        // A still-running worker may retain a snapshot and an ID reservation. Preserve those
        // owners and their visible debt instead of racing it with synthetic cleanup.
        if (!workersStopped) return;
        if (ownerThread) {
            RtAssetBuildCompletion completion;
            while ((completion = pollCompletion()) != null) {
                if (completion.result() != null) completion.result().close();
            }
        } else {
            discardUnpublishedCompletionsFromShutdownHook();
        }
        synchronized (lock) {
            if (buildingCount != 0 || activeResultLeases != 0 || reservedResultBytes.getAcquire() != 0L) {
                gateFailed = true;
            }
            ids.clear();
        }
    }

    /** Discards only completions that have never crossed the owner-thread publication boundary. */
    private void discardUnpublishedCompletionsFromShutdownHook() {
        Slot slot;
        while ((slot = completed.poll()) != null) {
            RtAssetBuildCompletion completion;
            synchronized (lock) {
                if (slot.state != COMPLETED || slot.completion == null) {
                    gateFailed = true;
                    continue;
                }
                completion = slot.completion;
                slot.completion = null;
                slot.stamp = null;
                slot.state = FREE;
                freeStack[freeSize++] = slot.index;
                completionsPolled++;
                record(completion.status());
            }
            if (completion.result() != null) completion.result().discardUnpublished();
        }
    }

    void releaseResult(long leaseToken, long bytes) {
        if (leaseToken <= 0L || bytes < 0L) throw new IllegalArgumentException("invalid result release");
        releaseBytes(bytes);
        synchronized (lock) {
            activeResultLeases--;
            resultsReleased++;
            if (activeResultLeases < 0) {
                activeResultLeases = 0;
                gateFailed = true;
            }
        }
    }

    void duplicateResultRelease() {
        synchronized (lock) {
            duplicateResultReleases++;
            gateFailed = true;
        }
    }

    boolean publishResult(
            RtSectionAssetIdLedger.Reservation reservation,
            RtSectionAssetIds prepared
    ) {
        if (reservation != null && !ids.commit(reservation, prepared)) return false;
        synchronized (lock) {
            activeResultLeases++;
            maximumActiveResultLeases = Math.max(maximumActiveResultLeases, activeResultLeases);
        }
        return true;
    }

    void discardResult(RtSectionAssetIdLedger.Reservation reservation, long bytes) {
        if (reservation != null) ids.rollback(reservation);
        releaseBytes(bytes);
    }

    private void workerLoop() {
        RtSectionAssetBuilder builder = new RtSectionAssetBuilder();
        while (true) {
            Slot slot;
            try {
                slot = ready.take();
            } catch (InterruptedException interrupted) {
                if (closed) return;
                continue;
            }
            RtSectionSnapshot section;
            RtSnapshotTaskStamp stamp;
            synchronized (lock) {
                if (slot.state != PENDING) continue;
                section = slot.snapshot;
                stamp = slot.stamp;
                slot.snapshot = null;
                if (pendingBySection.get(stamp.key()) == slot) {
                    pendingBySection.remove(stamp.key());
                }
                slot.state = BUILDING;
                buildingCount++;
                started++;
            }
            long startedNanos = System.nanoTime();
            RtAssetBuildCompletion completion = build(builder, section, stamp, startedNanos);
            try {
                section.close();
            } catch (Throwable releaseFailure) {
                if (completion.result() != null) completion.result().discardUnpublished();
                completion = terminal(RtAssetBuildStatus.FAILURE, stamp, startedNanos);
            }
            latency.record(completion.durationNanos());
            synchronized (lock) {
                slot.completion = completion;
                slot.state = COMPLETED;
                if (!completed.offer(slot)) {
                    if (completion.result() != null) completion.result().discardUnpublished();
                    slot.completion = new RtAssetBuildCompletion(
                            RtAssetBuildStatus.FAILURE, stamp, null,
                            completion.durationNanos(), 0L
                    );
                    gateFailed = true;
                    if (!completed.offer(slot)) {
                        throw new IllegalStateException("completion capacity invariant failed");
                    }
                }
                buildingCount--;
            }
        }
    }

    private RtAssetBuildCompletion build(
            RtSectionAssetBuilder builder,
            RtSectionSnapshot section,
            RtSnapshotTaskStamp stamp,
            long startedNanos
    ) {
        long reserved = 0L;
        RtSectionAssetIdLedger.Reservation idReservation = null;
        try {
            RtSectionAssetPlan plan = builder.preflight(section);
            if (!plan.buildable()) return terminal(plan.status(), stamp, startedNanos);
            reserved = plan.reservationBytes();
            if (reserved > perResultByteCapacity || !reserveBytes(reserved)) {
                return terminal(RtAssetBuildStatus.BACKPRESSURE, stamp, startedNanos);
            }
            idReservation = plan.quadCount() == 0
                    ? ids.reserveExisting(stamp.key(), stamp.levelEpoch(), stamp.recordGeneration())
                    : ids.reserve(stamp.key(), stamp.levelEpoch(), stamp.recordGeneration());
            if (idReservation == RtSectionAssetIdLedger.Reservation.BUSY
                    || plan.quadCount() != 0 && idReservation == null) {
                releaseBytes(reserved);
                return terminal(RtAssetBuildStatus.BACKPRESSURE, stamp, startedNanos);
            }
            RtBuiltSectionAssets builtAssets = builder.build(plan, idReservation);
            long token = nextResultLease.updateAndGet(previous -> {
                if (previous == Long.MAX_VALUE) throw new IllegalStateException("result lease token overflow");
                return previous + 1L;
            });
            RtSectionAssetIds prepared = idReservation == null ? null : ids.prepare(idReservation);
            RtAssetBuildResult result = new RtAssetBuildResult(
                    this, token, stamp, plan.resources(), prepared,
                    idReservation, builtAssets, reserved
            );
            RtAssetBuildStatus status = builtAssets.quadCount() == 0
                    ? RtAssetBuildStatus.EMPTY : RtAssetBuildStatus.BUILT;
            return new RtAssetBuildCompletion(
                    status, stamp, result, elapsed(startedNanos), reserved
            );
        } catch (IllegalArgumentException invalid) {
            if (idReservation != null) ids.rollback(idReservation);
            if (reserved != 0L) releaseBytes(reserved);
            return terminal(RtAssetBuildStatus.INVALID_INPUT, stamp, startedNanos);
        } catch (Throwable failure) {
            if (idReservation != null) ids.rollback(idReservation);
            if (reserved != 0L) releaseBytes(reserved);
            return terminal(RtAssetBuildStatus.FAILURE, stamp, startedNanos);
        }
    }

    private RtAssetBuildCompletion terminal(
            RtAssetBuildStatus status,
            RtSnapshotTaskStamp stamp,
            long startedNanos
    ) {
        return new RtAssetBuildCompletion(status, stamp, null, elapsed(startedNanos), 0L);
    }

    private boolean reserveBytes(long bytes) {
        while (true) {
            long current = reservedResultBytes.getAcquire();
            long next;
            try {
                next = Math.addExact(current, bytes);
            } catch (ArithmeticException overflow) {
                return false;
            }
            if (next > resultByteCapacity) return false;
            if (!reservedResultBytes.compareAndSet(current, next)) continue;
            synchronized (lock) {
                maximumReservedResultBytes = Math.max(maximumReservedResultBytes, next);
            }
            return true;
        }
    }

    private void releaseBytes(long bytes) {
        long remaining = reservedResultBytes.addAndGet(-bytes);
        if (remaining < 0L) {
            reservedResultBytes.setRelease(0L);
            synchronized (lock) {
                gateFailed = true;
            }
        }
    }

    private void record(RtAssetBuildStatus status) {
        statusCounts[status.ordinal()]++;
        switch (status) {
            case BUILT -> built++;
            case EMPTY -> empty++;
            case STALE -> stale++;
            case BACKPRESSURE -> backpressure++;
            case BLOCKED_RESOURCE_GENERATION, BLOCKED_FLUID_ASSETS,
                    BLOCKED_AMBIENT_OCCLUSION, BLOCKED_ANIMATION_CLOCK,
                    BLOCKED_ORIGIN_PRECISION -> blocked++;
            case FAILURE, INVALID_INPUT -> {
                failures++;
                gateFailed = true;
            }
            default -> {
            }
        }
    }

    private void requireCompletionOwnerThread() {
        if (Thread.currentThread().threadId() == completionOwnerThreadId) return;
        synchronized (lock) {
            gateFailed = true;
        }
        throw new IllegalStateException("G7 completions must be polled and closed by their owner thread");
    }

    private static long elapsed(long startedNanos) {
        return Math.max(0L, System.nanoTime() - startedNanos);
    }

    private static final class Slot {
        final int index;
        byte state = FREE;
        RtSectionSnapshot snapshot;
        RtSnapshotTaskStamp stamp;
        RtAssetBuildCompletion completion;

        Slot(int index) {
            this.index = index;
        }
    }
}
