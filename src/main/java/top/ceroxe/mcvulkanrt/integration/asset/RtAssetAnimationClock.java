package top.ceroxe.mcvulkanrt.integration.asset;

/** Client-thread vanilla-tick clock with latest-phase coalescing and fixed memory. */
final class RtAssetAnimationClock {
    private final long resourceGeneration;
    private final RtAnimatedTextureTimeline[] timelines;
    private final int[] currentPhases;
    private final int[] publishedPhases;
    private final long[] dirtyWords;
    private long ownerThreadId = -1L;
    private int pollCursor;
    private long ticks;
    private long phaseChanges;
    private long coalescedChanges;
    private long handedOff;
    private boolean failed;

    RtAssetAnimationClock(RtAssetResourceGeneration resources) {
        this(resources.generation(), copyTimelines(resources));
    }

    RtAssetAnimationClock(long resourceGeneration, RtAnimatedTextureTimeline... timelines) {
        if (resourceGeneration < 0L) throw new IllegalArgumentException("resourceGeneration");
        this.resourceGeneration = resourceGeneration;
        this.timelines = timelines.clone();
        for (RtAnimatedTextureTimeline timeline : this.timelines) {
            if (timeline == null) throw new NullPointerException("timeline");
        }
        currentPhases = new int[timelines.length];
        publishedPhases = new int[timelines.length];
        dirtyWords = new long[(currentPhases.length + 63) >>> 6];
    }

    void tick() {
        requireOwner();
        ticks = increment(ticks);
        for (int index = 0; index < currentPhases.length; index++) {
            RtAnimatedTextureTimeline timeline = timelines[index];
            int previous = currentPhases[index];
            int next = previous + 1 == timeline.phaseCount() ? 0 : previous + 1;
            currentPhases[index] = next;
            if (timeline.phase(previous) == timeline.phase(next)) continue;
            int word = index >>> 6;
            long mask = 1L << index;
            boolean dirty = (dirtyWords[word] & mask) != 0L;
            if (timeline.phase(publishedPhases[index]) == timeline.phase(next)) {
                if (dirty) coalescedChanges = increment(coalescedChanges);
                dirtyWords[word] &= ~mask;
                phaseChanges = increment(phaseChanges);
                continue;
            }
            if (dirty) coalescedChanges = increment(coalescedChanges);
            dirtyWords[word] |= mask;
            phaseChanges = increment(phaseChanges);
        }
    }

    int drainTo(RtAnimationTextureSink sink, int maximum) {
        requireOwner();
        if (sink == null) throw new NullPointerException("sink");
        if (maximum < 0) throw new IllegalArgumentException("maximum must be non-negative");
        int drained = 0;
        while (drained < maximum) {
            int index = nextDirtyIndex();
            if (index < 0) break;
            RtAnimatedTextureTimeline timeline = timelines[index];
            if (!sink.offer(resourceGeneration, timeline.phase(currentPhases[index]))) break;
            publishedPhases[index] = currentPhases[index];
            dirtyWords[index >>> 6] &= ~(1L << index);
            pollCursor = index + 1 == currentPhases.length ? 0 : index + 1;
            handedOff = increment(handedOff);
            drained++;
        }
        return drained;
    }

    Snapshot snapshot() {
        int dirty = 0;
        for (long word : dirtyWords) dirty += Long.bitCount(word);
        return new Snapshot(resourceGeneration, currentPhases.length, dirty,
                ticks, phaseChanges, coalescedChanges, handedOff, failed);
    }

    private int nextDirtyIndex() {
        int length = currentPhases.length;
        for (int offset = 0; offset < length; offset++) {
            int index = pollCursor + offset;
            if (index >= length) index -= length;
            if ((dirtyWords[index >>> 6] & 1L << index) != 0L) return index;
        }
        return -1;
    }

    private void requireOwner() {
        long current = Thread.currentThread().threadId();
        if (ownerThreadId == -1L) {
            ownerThreadId = current;
        } else if (ownerThreadId != current) {
            failed = true;
            throw new IllegalStateException("animation clock crossed its client-thread owner");
        }
    }

    private long increment(long value) {
        if (value == Long.MAX_VALUE) {
            failed = true;
            return Long.MAX_VALUE;
        }
        return value + 1L;
    }

    private static RtAnimatedTextureTimeline[] copyTimelines(RtAssetResourceGeneration resources) {
        RtAnimatedTextureTimeline[] result =
                new RtAnimatedTextureTimeline[resources.animatedTextureCount()];
        for (int index = 0; index < result.length; index++) {
            result[index] = resources.animatedTexture(index);
        }
        return result;
    }

    record Snapshot(
            long resourceGeneration,
            int animatedTextures,
            int dirtyTextures,
            long ticks,
            long phaseChanges,
            long coalescedChanges,
            long handedOff,
            boolean failed
    ) {
    }
}
