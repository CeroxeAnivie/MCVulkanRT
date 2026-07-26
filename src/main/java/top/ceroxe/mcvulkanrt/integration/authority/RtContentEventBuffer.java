package top.ceroxe.mcvulkanrt.integration.authority;

/**
 * Bounded primitive FIFO between G3 final-state reconciliation and G4 dependency mutation.
 *
 * <p>Raw events are preserved in sequence order, while G3 is free to coalesce expensive owner
 * queries. This is the ordering barrier that prevents a light Runnable from being interpreted
 * against a generation that has not yet been reconciled.</p>
 */
final class RtContentEventBuffer {
    static final int DEFAULT_CAPACITY = 1 << 16;

    private final int capacity;
    private final int mask;
    private final long[] sequence;
    private final int[] eventType;
    private final int[] flags;
    private final long[] subject;
    private final long[] secondary;
    private final long[] payload0;
    private final long[] payload1;
    private final long[] capturedGeneration;
    private long writePosition;
    private long readPosition;
    private int maximumDepth;

    RtContentEventBuffer() {
        this(DEFAULT_CAPACITY);
    }

    RtContentEventBuffer(int capacity) {
        if (capacity < 64 || Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("content event capacity must be a power of two >= 64");
        }
        this.capacity = capacity;
        this.mask = capacity - 1;
        this.sequence = new long[capacity];
        this.eventType = new int[capacity];
        this.flags = new int[capacity];
        this.subject = new long[capacity];
        this.secondary = new long[capacity];
        this.payload0 = new long[capacity];
        this.payload1 = new long[capacity];
        this.capturedGeneration = new long[capacity];
    }

    boolean offer(
            long sequence,
            int eventType,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long capturedGeneration
    ) {
        if (writePosition - readPosition >= capacity) return false;
        int index = (int) writePosition & mask;
        this.sequence[index] = sequence;
        this.eventType[index] = eventType;
        this.flags[index] = flags;
        this.subject[index] = subject;
        this.secondary[index] = secondary;
        this.payload0[index] = payload0;
        this.payload1[index] = payload1;
        this.capturedGeneration[index] = capturedGeneration;
        writePosition++;
        int depth = depth();
        if (depth > maximumDepth) maximumDepth = depth;
        return true;
    }

    int drain(Handler handler, int limit, long startedNanos, long timeLimitNanos) {
        int work = 0;
        while (readPosition != writePosition && work < limit
                && (work == 0 || System.nanoTime() - startedNanos < timeLimitNanos)) {
            int index = (int) readPosition & mask;
            // Detach before dispatch. A malformed event permanently fails the gate but must not
            // poison the FIFO head and consume the same frame budget forever.
            readPosition++;
            handler.accept(
                    sequence[index], eventType[index], flags[index], subject[index], secondary[index],
                    payload0[index], payload1[index], capturedGeneration[index]
            );
            work++;
        }
        return work;
    }

    void clear() {
        readPosition = writePosition;
    }

    int depth() {
        return Math.toIntExact(writePosition - readPosition);
    }

    int maximumDepth() {
        return maximumDepth;
    }

    @FunctionalInterface
    interface Handler {
        void accept(
                long sequence,
                int eventType,
                int flags,
                long subject,
                long secondary,
                long payload0,
                long payload1,
                long capturedGeneration
        );
    }
}
