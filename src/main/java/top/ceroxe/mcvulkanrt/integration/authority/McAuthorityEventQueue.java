package top.ceroxe.mcvulkanrt.integration.authority;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Preallocated bounded MPMC transport for G2 authority facts.
 *
 * <p>Each slot uses a generation sequence. A producer publishes fields with a release store;
 * the consumer reads them only after an acquire load and releases the slot in a finally block.
 * A full queue is never waited on: the event is rejected, counted, and permanently fails G2.</p>
 */
public final class McAuthorityEventQueue {
    // A 32-chunk radius contains 65x65 columns. Reserving 2^18 slots covers a full
    // dual-layer vertical light fanout plus membership/content events without relying on
    // consumer timing, while keeping the fixed primitive footprint below 27 MiB.
    public static final int DEFAULT_CAPACITY = 1 << 18;
    // The consumer sees the derived queue sequence plus ten stored longs and two ints.
    public static final int LOGICAL_EVENT_BYTES = Long.BYTES * 11 + Integer.BYTES * 2;
    // The sequence is the claimed queue position, so it does not consume per-slot storage.
    public static final int STORED_EVENT_BYTES = Long.BYTES * 10 + Integer.BYTES * 2;
    public static final int SLOT_METADATA_BYTES = Long.BYTES;
    public static final int RESERVED_PRIMITIVE_BYTES_PER_SLOT = STORED_EVENT_BYTES + SLOT_METADATA_BYTES;

    private static final VarHandle LONG_ARRAY = MethodHandles.arrayElementVarHandle(long[].class);

    private final int capacity;
    private final int mask;
    private final long[] slotSequence;
    private final long[] monotonicNanos;
    private final long[] producerThreadId;
    private final int[] eventType;
    private final int[] flags;
    private final long[] subject;
    private final long[] secondary;
    private final long[] payload0;
    private final long[] payload1;
    private final long[] payload2;
    private final long[] payload3;
    private final long[] payload4;
    private final long[] payload5;
    private final AtomicLong enqueuePosition = new AtomicLong();
    private final AtomicLong dequeuePosition = new AtomicLong();
    private final AtomicLong overflowCount = new AtomicLong();

    public McAuthorityEventQueue() {
        this(DEFAULT_CAPACITY);
    }

    public McAuthorityEventQueue(int capacity) {
        if (capacity < 64 || Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("authority queue capacity must be a power of two >= 64");
        }
        this.capacity = capacity;
        this.mask = capacity - 1;
        this.slotSequence = new long[capacity];
        this.monotonicNanos = new long[capacity];
        this.producerThreadId = new long[capacity];
        this.eventType = new int[capacity];
        this.flags = new int[capacity];
        this.subject = new long[capacity];
        this.secondary = new long[capacity];
        this.payload0 = new long[capacity];
        this.payload1 = new long[capacity];
        this.payload2 = new long[capacity];
        this.payload3 = new long[capacity];
        this.payload4 = new long[capacity];
        this.payload5 = new long[capacity];
        for (int i = 0; i < capacity; i++) {
            slotSequence[i] = i;
        }
    }

    public boolean offer(
            McAuthorityEventType type,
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
        Objects.requireNonNull(type, "type");
        long position;
        int index;
        while (true) {
            position = enqueuePosition.getAcquire();
            index = (int) position & mask;
            long availableSequence = (long) LONG_ARRAY.getAcquire(slotSequence, index);
            long difference = availableSequence - position;
            if (difference == 0L) {
                if (enqueuePosition.compareAndSet(position, position + 1L)) break;
            } else if (difference < 0L) {
                overflowCount.incrementAndGet();
                return false;
            } else {
                Thread.onSpinWait();
            }
        }

        monotonicNanos[index] = System.nanoTime();
        producerThreadId[index] = Thread.currentThread().threadId();
        eventType[index] = type.id();
        this.flags[index] = flags;
        this.subject[index] = subject;
        this.secondary[index] = secondary;
        this.payload0[index] = payload0;
        this.payload1[index] = payload1;
        this.payload2[index] = payload2;
        this.payload3[index] = payload3;
        this.payload4[index] = payload4;
        this.payload5[index] = payload5;
        LONG_ARRAY.setRelease(slotSequence, index, position + 1L);
        return true;
    }

    public boolean poll(McAuthorityEventConsumer consumer) {
        Objects.requireNonNull(consumer, "consumer");
        long position;
        int index;
        while (true) {
            position = dequeuePosition.getAcquire();
            index = (int) position & mask;
            long publishedSequence = (long) LONG_ARRAY.getAcquire(slotSequence, index);
            long difference = publishedSequence - (position + 1L);
            if (difference == 0L) {
                if (dequeuePosition.compareAndSet(position, position + 1L)) break;
            } else if (difference < 0L) {
                return false;
            } else {
                Thread.onSpinWait();
            }
        }

        try {
            consumer.accept(
                    position,
                    monotonicNanos[index],
                    producerThreadId[index],
                    eventType[index],
                    flags[index],
                    subject[index],
                    secondary[index],
                    payload0[index],
                    payload1[index],
                    payload2[index],
                    payload3[index],
                    payload4[index],
                    payload5[index]
            );
        } finally {
            // Releasing even when diagnostic code fails prevents one bad consumer from leaking
            // queue capacity and turning all later authority callbacks into hidden deadlock.
            LONG_ARRAY.setRelease(slotSequence, index, position + capacity);
        }
        return true;
    }

    public int drainTo(McAuthorityEventConsumer consumer, int limit) {
        if (limit < 0) throw new IllegalArgumentException("drain limit must be non-negative");
        int drained = 0;
        while (drained < limit && poll(consumer)) {
            drained++;
        }
        return drained;
    }

    public int capacity() {
        return capacity;
    }

    public long reservedPrimitiveBytes() {
        return (long) capacity * RESERVED_PRIMITIVE_BYTES_PER_SLOT;
    }

    public long acceptedCount() {
        return enqueuePosition.getAcquire();
    }

    public long consumedCount() {
        return dequeuePosition.getAcquire();
    }

    public long overflowCount() {
        return overflowCount.getAcquire();
    }

    public long depth() {
        return Math.max(0L, enqueuePosition.getAcquire() - dequeuePosition.getAcquire());
    }

    @Override
    public String toString() {
        return "McAuthorityEventQueue[capacity=" + capacity + ", depth=" + depth()
                + ", overflow=" + overflowCount() + ']';
    }
}
