package top.ceroxe.mcvulkanrt.integration.frame;

/** Fixed-capacity primitive ledger joining requested, scheduled and rendered revisions. */
final class RtFrameAdmissionLedger {
    private final long[] sequence;
    private final long[] minimumRevision;
    private final long[] scheduledRevision;
    private final int mask;
    private int size;
    private long oldestSequence = -1L;

    RtFrameAdmissionLedger(int capacity) {
        if (capacity < 2 || Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("frame ledger capacity must be a power of two >= 2");
        }
        sequence = new long[capacity];
        minimumRevision = new long[capacity];
        scheduledRevision = new long[capacity];
        java.util.Arrays.fill(sequence, -1L);
        mask = capacity - 1;
    }

    boolean hasCapacity() {
        return size < sequence.length;
    }

    int size() {
        return size;
    }

    int capacity() {
        return sequence.length;
    }

    void add(long frameSequence, long minimum, long scheduled) {
        if (!hasCapacity()) throw new IllegalStateException("frame admission ledger is full");
        if (size != 0 && frameSequence - oldestSequence != size) {
            throw new IllegalStateException("frame admission sequence is not contiguous");
        }
        int index = (int) frameSequence & mask;
        if (sequence[index] != -1L) throw new IllegalStateException("frame ledger slot collision");
        sequence[index] = frameSequence;
        minimumRevision[index] = minimum;
        scheduledRevision[index] = scheduled;
        if (size == 0) oldestSequence = frameSequence;
        size++;
    }

    Match match(long frameSequence) {
        int index = (int) frameSequence & mask;
        return sequence[index] == frameSequence
                ? new Match(minimumRevision[index], scheduledRevision[index]) : null;
    }

    int retireThrough(long frameSequence) {
        if (size == 0 || frameSequence < oldestSequence) return 0;
        long availableThrough = oldestSequence + size - 1L;
        long boundedThrough = Math.min(frameSequence, availableThrough);
        int retired = Math.toIntExact(boundedThrough - oldestSequence + 1L);
        for (int offset = 0; offset < retired; offset++) {
            sequence[(int) (oldestSequence + offset) & mask] = -1L;
        }
        size -= retired;
        oldestSequence = size == 0 ? -1L : boundedThrough + 1L;
        return retired;
    }

    void clear() {
        java.util.Arrays.fill(sequence, -1L);
        size = 0;
        oldestSequence = -1L;
    }

    record Match(long minimumRevision, long scheduledRevision) {
    }
}
