package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;
import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordView;

import java.util.concurrent.atomic.AtomicLong;

/** Owns G5 admission counters, latency, trace, thread binding and terminal health. */
final class RtSnapshotGateDiagnostics {
    private static final long UNBOUND_THREAD = 0L;

    private final RtSnapshotLatencyHistogram latency = new RtSnapshotLatencyHistogram();
    private final RtSnapshotTrace trace;
    private final AtomicLong released = new AtomicLong();
    private final AtomicLong duplicateOrStaleReleases = new AtomicLong();

    private long ownerThreadId = UNBOUND_THREAD;
    private long nextCaptureTicket = 1L;
    private long attempts;
    private long captured;
    private long notReady;
    private long backpressure;
    private long stale;
    private long invalidSource;
    private long sourceFailures;
    private long wrongThread;
    private long closedAttempts;
    private long maximumDurationNanos;
    private long secondMaximumDurationNanos;
    private volatile boolean terminalFailure;
    private volatile boolean closed;

    RtSnapshotGateDiagnostics(int traceCapacity) {
        trace = new RtSnapshotTrace(traceCapacity);
    }

    synchronized long beginAttempt() {
        attempts++;
        if (nextCaptureTicket <= 0L || nextCaptureTicket == Long.MAX_VALUE) {
            terminalFailure = true;
            return 0L;
        }
        return nextCaptureTicket++;
    }

    synchronized boolean enterOwnerThread() {
        long current = Thread.currentThread().threadId();
        if (ownerThreadId == UNBOUND_THREAD) ownerThreadId = current;
        return ownerThreadId == current;
    }

    boolean closed() {
        return closed;
    }

    synchronized <T> RtSnapshotCaptureResult<T> rejected(
            RtAuthorityRecordKind kind,
            long ticket,
            long key,
            RtAuthorityRecordView record,
            RtSnapshotCaptureStatus status,
            long started
    ) {
        return rejected(
                kind, ticket, key, record, status,
                RtSnapshotFailureStage.NONE, 0L, started
        );
    }

    synchronized <T> RtSnapshotCaptureResult<T> rejected(
            RtAuthorityRecordKind kind,
            long ticket,
            long key,
            RtAuthorityRecordView record,
            RtSnapshotCaptureStatus status,
            RtSnapshotFailureStage failureStage,
            long dependencyFingerprint,
            long started
    ) {
        switch (status) {
            case NOT_READY -> notReady++;
            case BACKPRESSURE -> backpressure++;
            case STALE -> stale++;
            case INVALID_SOURCE -> {
                invalidSource++;
                terminalFailure = true;
            }
            case SOURCE_FAILURE -> {
                sourceFailures++;
                terminalFailure = true;
            }
            case WRONG_THREAD -> {
                wrongThread++;
                terminalFailure = true;
            }
            case CLOSED -> closedAttempts++;
            case CAPTURED -> throw new IllegalArgumentException("captured is not a rejection");
        }
        record(
                ticket, kind, status, key, record,
                dependencyFingerprint, failureStage, started
        );
        return RtSnapshotCaptureResult.rejected(status, failureStage, dependencyFingerprint);
    }

    synchronized void captured(
            long ticket,
            RtAuthorityRecordKind kind,
            long key,
            RtAuthorityRecordView record,
            long dependencyFingerprint,
            long started
    ) {
        captured++;
        record(
                ticket, kind, RtSnapshotCaptureStatus.CAPTURED,
                key, record, dependencyFingerprint, RtSnapshotFailureStage.NONE, started
        );
    }

    void release(RtSectionSnapshotPool pool, RtSectionSnapshotPool.Slot slot, long leaseToken) {
        if (pool.release(slot, leaseToken)) {
            released.incrementAndGet();
        } else {
            duplicateOrStaleReleases.incrementAndGet();
            terminalFailure = true;
        }
    }

    synchronized void close(RtSectionSnapshotPool pool) {
        if (!enterOwnerThread()) {
            wrongThread++;
            terminalFailure = true;
            return;
        }
        closed = true;
        if (pool.activeLeases() != 0) terminalFailure = true;
    }

    /**
     * JVM shutdown cleanup has no Minecraft capture owner. It may close the diagnostic boundary,
     * but it must not manufacture a WRONG_THREAD runtime failure; any remaining pool lease stays
     * visible as terminal debt and is therefore still fail-closed.
     */
    synchronized void closeFromShutdownHook(RtSectionSnapshotPool pool) {
        closed = true;
        if (pool.activeLeases() != 0) terminalFailure = true;
    }

    synchronized RtSnapshotFactorySnapshot snapshot(RtSectionSnapshotPool pool) {
        long releaseCount = released.getAcquire();
        long releaseFailures = duplicateOrStaleReleases.getAcquire();
        long overwritten = trace.overwritten();
        long poolBytes = pool.bytesPerSlot() * pool.capacity();
        long traceBytes = trace.boundedPayloadBytes();
        return new RtSnapshotFactorySnapshot(
                ownerThreadId,
                attempts, captured, notReady, backpressure, stale,
                invalidSource, sourceFailures, wrongThread, closedAttempts,
                releaseCount, releaseFailures,
                latency.samples(), latency.percentileUpperBoundNanos(95),
                maximumDurationNanos, secondMaximumDurationNanos,
                pool.capacity(), pool.activeLeases(), pool.maximumActiveLeases(),
                pool.bytesPerSlot(), poolBytes,
                trace.capacity(), traceBytes, poolBytes + traceBytes,
                trace.nextSequence(), overwritten, closed,
                terminalFailure || releaseFailures != 0L
        );
    }

    RtSnapshotTraceEntry traceEntry(long sequence) {
        return trace.entry(sequence);
    }

    private void record(
            long ticket,
            RtAuthorityRecordKind kind,
            RtSnapshotCaptureStatus status,
            long key,
            RtAuthorityRecordView record,
            long fingerprint,
            RtSnapshotFailureStage failureStage,
            long started
    ) {
        long duration = Math.max(0L, System.nanoTime() - started);
        latency.record(duration);
        if (duration >= maximumDurationNanos) {
            secondMaximumDurationNanos = maximumDurationNanos;
            maximumDurationNanos = duration;
        } else if (duration > secondMaximumDurationNanos) {
            secondMaximumDurationNanos = duration;
        }
        trace.record(
                ticket, kind, status, key,
                record == null ? 0L : record.levelEpoch(),
                record == null ? 0L : record.generation(),
                fingerprint, failureStage, duration
        );
    }
}
