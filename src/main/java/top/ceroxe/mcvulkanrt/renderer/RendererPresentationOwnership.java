package top.ceroxe.mcvulkanrt.renderer;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Single owner for the world-local RT presentation generation.
 *
 * <p>The presentation transaction is the only writer. Foreground scheduling
 * and diagnostics may query this owner, but neither can manufacture ownership
 * from cache coverage or telemetry.</p>
 */
final class RendererPresentationOwnership {
    private final AtomicLong currentWorldAcceptedFrames = new AtomicLong();

    void recordAcceptedFrame() {
        currentWorldAcceptedFrames.incrementAndGet();
    }

    void resetWorld() {
        currentWorldAcceptedFrames.set(0L);
    }

    boolean hasCommittedFrame() {
        return currentWorldAcceptedFrames.get() > 0L;
    }

    long acceptedFrameCount() {
        return currentWorldAcceptedFrames.get();
    }
}
