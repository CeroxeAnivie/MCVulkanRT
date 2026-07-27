package top.ceroxe.mcvulkanrt.integration.snapshot;

import top.ceroxe.mcvulkanrt.integration.authority.RtAuthorityRecordKind;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/** Bounded primitive trace; synchronized read/write keeps overwritten slots from tearing. */
final class RtSnapshotTrace {
    static final int DEFAULT_CAPACITY = 1 << 16;
    private static final long UNPUBLISHED = Long.MIN_VALUE;

    private final int capacity;
    private final int mask;
    private final AtomicLong nextSequence = new AtomicLong();
    private final AtomicLongArray published;
    private final long[] tickets;
    private final long[] nanos;
    private final long[] keys;
    private final long[] levelEpochs;
    private final long[] generations;
    private final long[] fingerprints;
    private final long[] durations;
    private final byte[] kinds;
    private final byte[] statuses;
    private final byte[] failureStages;

    RtSnapshotTrace(int capacity) {
        if (capacity <= 0 || Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("trace capacity must be a positive power of two");
        }
        this.capacity = capacity;
        this.mask = capacity - 1;
        this.published = new AtomicLongArray(capacity);
        for (int index = 0; index < capacity; index++) published.set(index, UNPUBLISHED);
        tickets = new long[capacity];
        nanos = new long[capacity];
        keys = new long[capacity];
        levelEpochs = new long[capacity];
        generations = new long[capacity];
        fingerprints = new long[capacity];
        durations = new long[capacity];
        kinds = new byte[capacity];
        statuses = new byte[capacity];
        failureStages = new byte[capacity];
    }

    synchronized void record(
            long ticket,
            RtAuthorityRecordKind kind,
            RtSnapshotCaptureStatus status,
            long key,
            long levelEpoch,
            long generation,
            long fingerprint,
            RtSnapshotFailureStage failureStage,
            long durationNanos
    ) {
        long sequence = nextSequence.getAndIncrement();
        int index = (int) sequence & mask;
        published.set(index, UNPUBLISHED);
        tickets[index] = ticket;
        nanos[index] = System.nanoTime();
        keys[index] = key;
        levelEpochs[index] = levelEpoch;
        generations[index] = generation;
        fingerprints[index] = fingerprint;
        durations[index] = durationNanos;
        kinds[index] = (byte) kind.ordinal();
        statuses[index] = (byte) status.ordinal();
        failureStages[index] = (byte) failureStage.ordinal();
        published.set(index, sequence);
    }

    synchronized RtSnapshotTraceEntry entry(long sequence) {
        long next = nextSequence.getAcquire();
        if (sequence < Math.max(0L, next - capacity) || sequence >= next) return null;
        int index = (int) sequence & mask;
        if (published.getAcquire(index) != sequence) return null;
        return new RtSnapshotTraceEntry(
                sequence,
                tickets[index],
                nanos[index],
                RtAuthorityRecordKind.values()[Byte.toUnsignedInt(kinds[index])],
                RtSnapshotCaptureStatus.values()[Byte.toUnsignedInt(statuses[index])],
                keys[index], levelEpochs[index], generations[index], fingerprints[index],
                RtSnapshotFailureStage.values()[Byte.toUnsignedInt(failureStages[index])],
                durations[index]
        );
    }

    long nextSequence() {
        return nextSequence.getAcquire();
    }

    long overwritten() {
        return Math.max(0L, nextSequence() - capacity);
    }

    int capacity() {
        return capacity;
    }

    long boundedPayloadBytes() {
        // Eight long arrays (including publication) and three byte arrays. This intentionally
        // reports primitive payload, not VM-specific object headers or alignment.
        return (long) capacity * (Long.BYTES * 8L + Byte.BYTES * 3L);
    }
}
