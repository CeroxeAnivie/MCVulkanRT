package top.ceroxe.mcvulkanrt.integration.frame;

/**
 * Fixed-memory G11-to-G9 handoff history keyed by level epoch and environment revision.
 *
 * <p>Provider scene acceptance is asynchronous and may legitimately trail Minecraft extraction.
 * Retaining exact immutable half-frames allows G9 to consume the accepted revision without either
 * mixing it with the current camera or waiting on Provider work. A miss remains fail-closed.</p>
 */
final class RtFrameHandoffBuffer {
    static final int DEFAULT_CAPACITY = 1 << 11;

    private final RtFrameHandoffFrame[] entries;
    private final int mask;
    private long levelEpoch;
    private long lastOfferedRevision;
    private long prunedThroughRevision;
    private int size;
    private int maximumSize;
    private long offered;
    private long hits;
    private long misses;
    private long evictions;
    private long transitions;

    RtFrameHandoffBuffer() {
        this(DEFAULT_CAPACITY);
    }

    RtFrameHandoffBuffer(int capacity) {
        if (capacity <= 0 || Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("frame handoff capacity must be a positive power of two");
        }
        entries = new RtFrameHandoffFrame[capacity];
        mask = capacity - 1;
    }

    void offer(RtFrameHandoffFrame frame) {
        long candidateEpoch = frame.environmentLevelEpoch();
        long candidateRevision = frame.environmentRevision();
        if (levelEpoch == 0L || candidateEpoch > levelEpoch) {
            clearEntries();
            levelEpoch = candidateEpoch;
            lastOfferedRevision = 0L;
            prunedThroughRevision = 0L;
            transitions++;
        } else if (candidateEpoch < levelEpoch || candidateRevision <= lastOfferedRevision) {
            throw new IllegalStateException("frame handoff identity regressed or duplicated");
        }
        int index = (int) candidateRevision & mask;
        RtFrameHandoffFrame replaced = entries[index];
        if (replaced != null) {
            evictions++;
        } else {
            size++;
            maximumSize = Math.max(maximumSize, size);
        }
        entries[index] = frame;
        lastOfferedRevision = candidateRevision;
        offered++;
    }

    RtFrameHandoffFrame exact(long expectedLevelEpoch, long expectedRevision) {
        if (expectedLevelEpoch <= 0L || expectedRevision <= 0L || expectedLevelEpoch != levelEpoch) {
            misses++;
            return null;
        }
        RtFrameHandoffFrame candidate = entries[(int) expectedRevision & mask];
        if (candidate == null
                || candidate.environmentLevelEpoch() != expectedLevelEpoch
                || candidate.environmentRevision() != expectedRevision) {
            misses++;
            return null;
        }
        hits++;
        return candidate;
    }

    /** Releases frames older than the accepted handoff without scanning the full ring each frame. */
    void discardBefore(long expectedLevelEpoch, long expectedRevision) {
        if (expectedLevelEpoch != levelEpoch || expectedRevision <= 0L
                || expectedRevision - 1L <= prunedThroughRevision) return;
        long first = Math.max(prunedThroughRevision + 1L, expectedRevision - entries.length);
        for (long revision = first; revision < expectedRevision; revision++) {
            int index = (int) revision & mask;
            RtFrameHandoffFrame candidate = entries[index];
            if (candidate != null && candidate.environmentLevelEpoch() == expectedLevelEpoch
                    && candidate.environmentRevision() == revision) {
                entries[index] = null;
                size--;
            }
        }
        prunedThroughRevision = expectedRevision - 1L;
    }

    Snapshot snapshot() {
        return new Snapshot(
                entries.length, size, maximumSize, levelEpoch, lastOfferedRevision,
                offered, hits, misses, evictions, transitions
        );
    }

    void clear() {
        clearEntries();
        levelEpoch = 0L;
        lastOfferedRevision = 0L;
        prunedThroughRevision = 0L;
    }

    private void clearEntries() {
        java.util.Arrays.fill(entries, null);
        size = 0;
    }

    record Snapshot(
            int capacity,
            int size,
            int maximumSize,
            long levelEpoch,
            long lastOfferedRevision,
            long offered,
            long hits,
            long misses,
            long evictions,
            long transitions
    ) {
    }
}
