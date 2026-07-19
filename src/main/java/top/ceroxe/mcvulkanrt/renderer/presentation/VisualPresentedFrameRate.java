package top.ceroxe.mcvulkanrt.renderer.presentation;

import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Measures visible RT progress from uniquely presented GPU-shared images.
 *
 * <p>A render-loop iteration is not a visual frame when it redraws the same
 * imported image. The presentation bridge therefore records an observation
 * only after the shared-image blit and native acknowledgement both succeed.
 * Held frames, cached redraws, failed attempts, and sequence regressions never
 * refresh the last-progress timestamp, so a frozen image decays to zero FPS.
 * This mirrors an explicit-present ownership boundary instead of guessing
 * progress from CPU scheduling.</p>
 */
public final class VisualPresentedFrameRate {
    public static final long FAST_WINDOW_NANOS = 200_000_000L;
    public static final long LOW_WINDOW_NANOS = 250_000_000L;
    public static final long STABLE_WINDOW_NANOS = 1_000_000_000L;

    private final LongSupplier nanoTime;
    private long[] presentationNanos = new long[1024];
    private int head;
    private int size;
    private long firstUniquePresentationNanos = -1L;
    private long lastUniquePresentationNanos = -1L;
    private long lastUniqueSequence = -1L;
    private long uniquePresentations;
    private long ignoredNonProgressPresentations;
    private long maxCompletedStallNanos;
    private long lastObservedNanos;

    public VisualPresentedFrameRate() {
        this(System::nanoTime);
    }

    /** Clock injection keeps freeze/recovery behavior deterministic in tests. */
    public VisualPresentedFrameRate(LongSupplier nanoTime) {
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    }

    /**
     * Records a newly acknowledged GPU-shared image.
     *
     * @return {@code true} only when this sequence advances visible content
     */
    public synchronized boolean recordFreshSharedPresentation(long frameSequence) {
        if (frameSequence < 0L) {
            throw new IllegalArgumentException("presented frame sequence must not be negative");
        }
        long nowNanos = checkedNow();
        if (frameSequence <= lastUniqueSequence) {
            ignoredNonProgressPresentations++;
            return false;
        }
        if (lastUniquePresentationNanos >= 0L) {
            maxCompletedStallNanos = Math.max(
                    maxCompletedStallNanos,
                    nowNanos - lastUniquePresentationNanos
            );
        } else {
            firstUniquePresentationNanos = nowNanos;
        }
        lastUniquePresentationNanos = nowNanos;
        lastUniqueSequence = frameSequence;
        uniquePresentations++;
        add(nowNanos);
        evictAtOrBefore(nowNanos - STABLE_WINDOW_NANOS);
        return true;
    }

    public synchronized Snapshot snapshot() {
        long nowNanos = checkedNow();
        evictAtOrBefore(nowNanos - STABLE_WINDOW_NANOS);
        if (lastUniquePresentationNanos < 0L) {
            return Snapshot.empty(ignoredNonProgressPresentations);
        }
        long currentStallNanos = nowNanos - lastUniquePresentationNanos;
        long maxStallNanos = Math.max(maxCompletedStallNanos, currentStallNanos);
        return new Snapshot(
                rateTenths(nowNanos - FAST_WINDOW_NANOS, nowNanos, FAST_WINDOW_NANOS),
                rateTenths(nowNanos - STABLE_WINDOW_NANOS, nowNanos, STABLE_WINDOW_NANOS),
                lowQuarterSecondRateTenths(nowNanos),
                currentStallNanos,
                maxStallNanos,
                uniquePresentations,
                ignoredNonProgressPresentations,
                lastUniqueSequence
        );
    }

    private long lowQuarterSecondRateTenths(long nowNanos) {
        long minimum = Long.MAX_VALUE;
        for (long windowEnd = nowNanos;
             windowEnd > firstUniquePresentationNanos && windowEnd > nowNanos - STABLE_WINDOW_NANOS;
             windowEnd -= LOW_WINDOW_NANOS) {
            long windowStart = Math.max(windowEnd - LOW_WINDOW_NANOS, firstUniquePresentationNanos);
            long rate = rateTenths(windowStart, windowEnd, LOW_WINDOW_NANOS);
            minimum = Math.min(minimum, rate);
        }
        return minimum == Long.MAX_VALUE ? 0L : minimum;
    }

    private long rateTenths(long exclusiveStartNanos, long inclusiveEndNanos, long windowNanos) {
        long count = 0L;
        for (int offset = 0; offset < size; offset++) {
            long timestamp = presentationNanos[(head + offset) % presentationNanos.length];
            if (timestamp > exclusiveStartNanos && timestamp <= inclusiveEndNanos) {
                count++;
            }
        }
        return Math.multiplyExact(count, 10_000_000_000L) / windowNanos;
    }

    private long checkedNow() {
        long nowNanos = nanoTime.getAsLong();
        if (nowNanos < 0L || nowNanos < lastObservedNanos) {
            throw new IllegalStateException("visual presentation clock must be non-negative and monotonic");
        }
        lastObservedNanos = nowNanos;
        return nowNanos;
    }

    private void add(long timestamp) {
        if (size == presentationNanos.length) {
            grow();
        }
        presentationNanos[(head + size) % presentationNanos.length] = timestamp;
        size++;
    }

    private void evictAtOrBefore(long cutoffNanos) {
        while (size > 0 && presentationNanos[head] <= cutoffNanos) {
            head = (head + 1) % presentationNanos.length;
            size--;
        }
    }

    private void grow() {
        long[] grown = new long[Math.multiplyExact(presentationNanos.length, 2)];
        for (int offset = 0; offset < size; offset++) {
            grown[offset] = presentationNanos[(head + offset) % presentationNanos.length];
        }
        presentationNanos = grown;
        head = 0;
    }

    public record Snapshot(
            long fps200msTenths,
            long fps1sTenths,
            long low250msTenths,
            long currentStallNanos,
            long maxStallNanos,
            long uniquePresentations,
            long ignoredNonProgressPresentations,
            long lastUniqueSequence
    ) {
        public Snapshot {
            if (fps200msTenths < 0L || fps1sTenths < 0L || low250msTenths < 0L
                    || currentStallNanos < 0L || maxStallNanos < 0L
                    || uniquePresentations < 0L || ignoredNonProgressPresentations < 0L
                    || lastUniqueSequence < -1L) {
                throw new IllegalArgumentException("visual presentation metrics must not be negative");
            }
        }

        private static Snapshot empty(long ignoredNonProgressPresentations) {
            return new Snapshot(0L, 0L, 0L, 0L, 0L, 0L, ignoredNonProgressPresentations, -1L);
        }
    }
}
