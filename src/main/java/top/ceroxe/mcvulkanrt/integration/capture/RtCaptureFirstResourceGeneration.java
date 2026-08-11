package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Reload generation owned by the direct capture-first lane.
 *
 * <p>The block-atlas upload is the last CPU-owned publication boundary shared by terrain and
 * prepared feature materials. A generation is therefore unavailable during a world reset and is
 * published only after that upload succeeds. The counter is process-monotonic so an asynchronous
 * worker can never mistake a later world for an older resource epoch.</p>
 */
public final class RtCaptureFirstResourceGeneration {
    private static final AtomicLong NEXT = new AtomicLong();
    private static final AtomicLong CURRENT = new AtomicLong();

    private RtCaptureFirstResourceGeneration() {
    }

    public static long current() {
        return CURRENT.getAcquire();
    }

    /** Invalidates capture admission before a world/resource transition is complete. */
    public static void invalidate() {
        CURRENT.setRelease(0L);
    }

    /** Publishes one new generation after vanilla has completed the block-atlas upload. */
    public static long publishAfterBlockAtlasUpload() {
        long generation = NEXT.updateAndGet(previous -> {
            if (previous == Long.MAX_VALUE) {
                throw new IllegalStateException("capture-first resource generation exhausted");
            }
            return previous + 1L;
        });
        CURRENT.setRelease(generation);
        return generation;
    }
}
