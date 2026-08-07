package top.ceroxe.mcvulkanrt.integration.lifecycle;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Preallocated multi-producer trace ring for the G1 lifecycle boundary.
 *
 * <p>The hot path writes only primitive fields. Snapshot allocation is restricted
 * to explicit diagnostics and tests, so submission cannot inherit logging or file
 * I/O latency.</p>
 */
public final class RtLifecycleTrace {
    public static final int DEFAULT_CAPACITY = 1 << 16;
    public static final int ENTRY_BYTES = Long.BYTES * 7 + Integer.BYTES * 6;

    private static final VarHandle LONG_ARRAY = MethodHandles.arrayElementVarHandle(long[].class);
    private static final long UNPUBLISHED = Long.MIN_VALUE;

    private final int capacity;
    private final int mask;
    private final AtomicLong nextSequence = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final long[] slotStamp;
    private final long[] monotonicNanos;
    private final long[] rendererEpoch;
    private final long[] subjectRevision;
    private final long[] resultRevision;
    private final long[] durationNanos;
    private final int[] eventType;
    private final int[] resultCode;
    private final int[] failureCode;
    private final int[] queueDepth;
    private final int[] inFlight;
    private final int[] flags;
    private final long[] producerThreadId;

    public RtLifecycleTrace() {
        this(DEFAULT_CAPACITY);
    }

    public RtLifecycleTrace(int capacity) {
        if (capacity < 64 || Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("trace capacity must be a power of two >= 64");
        }
        this.capacity = capacity;
        this.mask = capacity - 1;
        this.slotStamp = new long[capacity];
        this.monotonicNanos = new long[capacity];
        this.rendererEpoch = new long[capacity];
        this.subjectRevision = new long[capacity];
        this.resultRevision = new long[capacity];
        this.durationNanos = new long[capacity];
        this.eventType = new int[capacity];
        this.resultCode = new int[capacity];
        this.failureCode = new int[capacity];
        this.queueDepth = new int[capacity];
        this.inFlight = new int[capacity];
        this.flags = new int[capacity];
        this.producerThreadId = new long[capacity];
        java.util.Arrays.fill(slotStamp, UNPUBLISHED);
    }

    public void record(
            EventType type,
            ResultCode result,
            RtLifecycleFailureCode failure,
            long epoch,
            long subjectRevision,
            long resultRevision,
            int queueDepth,
            int inFlight,
            long durationNanos,
            int flags
    ) {
        long sequence = nextSequence.getAndIncrement();
        int index = (int) sequence & mask;
        // A delayed producer can meet a producer one full ring generation newer at the same
        // slot. Claiming the slot before touching its fields prevents both writers from mixing,
        // while the odd stamp makes an in-progress overwrite invisible to snapshots.
        if (!claimSlot(sequence, index)) {
            dropped.incrementAndGet();
            return;
        }

        monotonicNanos[index] = System.nanoTime();
        rendererEpoch[index] = epoch;
        this.subjectRevision[index] = subjectRevision;
        this.resultRevision[index] = resultRevision;
        this.durationNanos[index] = durationNanos;
        eventType[index] = type.id();
        resultCode[index] = result.id();
        failureCode[index] = failure.id();
        this.queueDepth[index] = queueDepth;
        this.inFlight[index] = inFlight;
        this.flags[index] = flags;
        producerThreadId[index] = Thread.currentThread().threadId();
        LONG_ARRAY.setRelease(slotStamp, index, publishedStamp(sequence));
    }

    public Snapshot snapshot() {
        long endExclusive = nextSequence.get();
        long startInclusive = Math.max(0L, endExclusive - capacity);
        List<Entry> entries = new ArrayList<>((int) Math.min(endExclusive, capacity));
        long inconsistentSlots = 0L;

        for (long sequence = startInclusive; sequence < endExclusive; sequence++) {
            int index = (int) sequence & mask;
            long expectedStamp = publishedStamp(sequence);
            long published = (long) LONG_ARRAY.getAcquire(slotStamp, index);
            if (published != expectedStamp) {
                inconsistentSlots++;
                continue;
            }
            Entry entry = new Entry(
                    sequence,
                    monotonicNanos[index],
                    rendererEpoch[index],
                    EventType.fromId(eventType[index]),
                    ResultCode.fromId(resultCode[index]),
                    RtLifecycleFailureCode.fromId(failureCode[index]),
                    subjectRevision[index],
                    resultRevision[index],
                    queueDepth[index],
                    inFlight[index],
                    durationNanos[index],
                    flags[index],
                    producerThreadId[index]
            );
            if ((long) LONG_ARRAY.getAcquire(slotStamp, index) != expectedStamp) {
                inconsistentSlots++;
                continue;
            }
            entries.add(entry);
        }

        return new Snapshot(
                capacity,
                ENTRY_BYTES,
                startInclusive,
                endExclusive,
                overwrittenCount(),
                dropped.get(),
                inconsistentSlots,
                List.copyOf(entries)
        );
    }

    public int capacity() {
        return capacity;
    }

    public long overwrittenCount() {
        return Math.max(0L, nextSequence.get() - capacity);
    }

    public long droppedCount() {
        return dropped.get();
    }

    private boolean claimSlot(long sequence, int index) {
        long writingStamp = writingStamp(sequence);
        int attempts = 4;
        while (attempts-- > 0) {
            long observed = (long) LONG_ARRAY.getAcquire(slotStamp, index);
            if (observed != UNPUBLISHED) {
                long observedSequence = observed >>> 1;
                if (observedSequence >= sequence) {
                    // This writer was descheduled for at least one full ring generation. Its
                    // evidence is already outside the retained window and must not overwrite it.
                    return false;
                }
                if ((observed & 1L) != 0L) {
                    return false;
                }
            }
            if (LONG_ARRAY.compareAndSet(slotStamp, index, observed, writingStamp)) return true;
            // A trace record is diagnostic evidence, never a reason to stall the owner.
        }
        return false;
    }

    private static long writingStamp(long sequence) {
        return (sequence << 1) | 1L;
    }

    private static long publishedStamp(long sequence) {
        return sequence << 1;
    }

    public enum EventType {
        START_REQUESTED(1),
        OPEN_COMPLETED(2),
        COMMAND_QUEUED(3),
        COMMAND_COMPLETED(4),
        COMMAND_REJECTED(5),
        PROVIDER_TERMINAL(6),
        CLOSE_REQUESTED(7),
        CLOSE_COMPLETED(8),
        WORKER_FAILURE(9);

        private static final EventType[] BY_ID = values();
        private final int id;

        EventType(int id) {
            this.id = id;
        }

        int id() {
            return id;
        }

        static EventType fromId(int id) {
            for (EventType value : BY_ID) {
                if (value.id == id) return value;
            }
            throw new IllegalArgumentException("unknown lifecycle trace event id: " + id);
        }
    }

    public enum ResultCode {
        STARTED(1),
        ACCEPTED(2),
        DEFERRED(3),
        REJECTED(4),
        FAILED(5),
        CLOSED(6);

        private static final ResultCode[] BY_ID = values();
        private final int id;

        ResultCode(int id) {
            this.id = id;
        }

        int id() {
            return id;
        }

        static ResultCode fromId(int id) {
            for (ResultCode value : BY_ID) {
                if (value.id == id) return value;
            }
            throw new IllegalArgumentException("unknown lifecycle trace result id: " + id);
        }
    }

    public record Entry(
            long sequence,
            long monotonicNanos,
            long rendererEpoch,
            EventType eventType,
            ResultCode resultCode,
            RtLifecycleFailureCode failureCode,
            long subjectRevision,
            long resultRevision,
            int queueDepth,
            int inFlight,
            long durationNanos,
            int flags,
            long producerThreadId
    ) {
    }

    public record Snapshot(
            int capacity,
            int entryBytes,
            long firstSequence,
            long nextSequence,
            long overwrittenCount,
            long droppedCount,
            long inconsistentSlots,
            List<Entry> entries
    ) {
        public Snapshot {
            entries = List.copyOf(entries);
        }
    }
}
