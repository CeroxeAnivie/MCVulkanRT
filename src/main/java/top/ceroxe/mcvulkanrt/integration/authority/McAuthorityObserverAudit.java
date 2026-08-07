package top.ceroxe.mcvulkanrt.integration.authority;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/** Single-consumer semantic and threading audit for events retained by the G2 queue. */
public final class McAuthorityObserverAudit implements McAuthorityEventConsumer {
    private static final long UNBOUND_THREAD = 0L;
    private static final long NO_SEQUENCE = -1L;

    private final AtomicLong consumerThreadId = new AtomicLong(UNBOUND_THREAD);
    private final AtomicLong sequenceViolations = new AtomicLong();
    private final AtomicLong invalidTypeEvents = new AtomicLong();
    private final AtomicLong producerThreadViolations = new AtomicLong();
    private final AtomicLong consumerThreadViolations = new AtomicLong();
    private final AtomicLong externalFailures = new AtomicLong();
    private final AtomicLongArray countsByType = new AtomicLongArray(McAuthorityEventType.count() + 1);
    private final RtAuthorityLatencyHistogram drainLatency = new RtAuthorityLatencyHistogram();
    private volatile long firstSequence = NO_SEQUENCE;
    private volatile long nextExpectedSequence = NO_SEQUENCE;
    private volatile long observedTypeMask;
    private volatile long drainPasses;
    private volatile long timedDrainPasses;
    private volatile long maximumObservedDepth;
    private volatile long maximumDrainBatch;
    private volatile long maximumDrainNanos;
    private volatile long secondMaximumDrainNanos;

    boolean enterDrain(long threadId) {
        long owner = consumerThreadId.getAcquire();
        if (owner == UNBOUND_THREAD && consumerThreadId.compareAndSet(UNBOUND_THREAD, threadId)) {
            return true;
        }
        if (consumerThreadId.getAcquire() == threadId) return true;
        consumerThreadViolations.incrementAndGet();
        return false;
    }

    void markExternalFailures(long count) {
        if (count <= 0L) throw new IllegalArgumentException("external failure count must be positive");
        externalFailures.addAndGet(count);
    }

    void recordDrain(long depthBefore, long drained, long durationNanos) {
        drainPasses++;
        if (depthBefore > maximumObservedDepth) maximumObservedDepth = depthBefore;
        if (drained > maximumDrainBatch) maximumDrainBatch = drained;
        // Empty client ticks are useful ownership passes but not event-batch latency samples.
        // Including them would let idle time dominate P95 and hide expensive active drains.
        if (drained <= 0L) return;
        timedDrainPasses++;
        drainLatency.record(durationNanos);
        if (durationNanos > maximumDrainNanos) {
            secondMaximumDrainNanos = maximumDrainNanos;
            maximumDrainNanos = durationNanos;
        } else if (durationNanos > secondMaximumDrainNanos) {
            secondMaximumDrainNanos = durationNanos;
        }
    }

    @Override
    public void accept(
            long sequence,
            long monotonicNanos,
            long producerThreadId,
            int eventType,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long payload2,
            long payload3,
            long payload4,
            long payload5
    ) {
        long expected = nextExpectedSequence;
        if (expected == NO_SEQUENCE) {
            firstSequence = sequence;
            expected = sequence;
        }
        if (sequence != expected) sequenceViolations.incrementAndGet();
        nextExpectedSequence = sequence + 1L;

        McAuthorityEventType type = McAuthorityEventType.fromId(eventType);
        if (type == null) {
            invalidTypeEvents.incrementAndGet();
        } else {
            countsByType.incrementAndGet(type.id());
            observedTypeMask |= 1L << (type.id() - 1);
        }

        long expectedProducer = consumerThreadId.getAcquire();
        if (expectedProducer == UNBOUND_THREAD || producerThreadId != expectedProducer) {
            producerThreadViolations.incrementAndGet();
        }
    }

    McAuthorityObserverSnapshot snapshot(McAuthorityEventQueue queue) {
        long[] counts = new long[countsByType.length()];
        for (int i = 1; i < counts.length; i++) {
            counts[i] = countsByType.getAcquire(i);
        }
        long overflow = queue.overflowCount();
        long sequence = sequenceViolations.getAcquire();
        long invalid = invalidTypeEvents.getAcquire();
        long producerThread = producerThreadViolations.getAcquire();
        long consumerThread = consumerThreadViolations.getAcquire();
        long external = externalFailures.getAcquire();
        return new McAuthorityObserverSnapshot(
                queue.capacity(),
                McAuthorityEventQueue.LOGICAL_EVENT_BYTES,
                McAuthorityEventQueue.STORED_EVENT_BYTES,
                queue.reservedPrimitiveBytes(),
                queue.acceptedCount(),
                queue.consumedCount(),
                queue.depth(),
                drainPasses,
                timedDrainPasses,
                maximumObservedDepth,
                maximumDrainBatch,
                drainLatency.percentileUpperBoundNanos(95),
                maximumDrainNanos,
                secondMaximumDrainNanos,
                overflow,
                sequence,
                invalid,
                producerThread,
                consumerThread,
                external,
                consumerThreadId.getAcquire(),
                firstSequence,
                nextExpectedSequence,
                observedTypeMask,
                counts,
                overflow != 0L || sequence != 0L || invalid != 0L || producerThread != 0L
                        || consumerThread != 0L || external != 0L
        );
    }

    long observedTypeMask() {
        return observedTypeMask;
    }

    boolean gateFailed(McAuthorityEventQueue queue) {
        return queue.overflowCount() != 0L
                || sequenceViolations.getAcquire() != 0L
                || invalidTypeEvents.getAcquire() != 0L
                || producerThreadViolations.getAcquire() != 0L
                || consumerThreadViolations.getAcquire() != 0L
                || externalFailures.getAcquire() != 0L;
    }
}
