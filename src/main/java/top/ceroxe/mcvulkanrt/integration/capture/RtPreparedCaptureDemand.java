package top.ceroxe.mcvulkanrt.integration.capture;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * One-bit demand owner for expensive final-geometry capture.
 *
 * <p>Vanilla may present hundreds of frames per second while the RT backend can consume only one
 * immutable scene sample per completed RT frame. Keeping this permit at the CPU-owned boundary
 * prevents unused vertex copies and mesh builds without blocking the render thread.</p>
 */
final class RtPreparedCaptureDemand {
    private static final int CLOSED = -1;
    private static final int IDLE = 0;
    private static final int REQUESTED = 1;

    private final AtomicInteger state = new AtomicInteger(REQUESTED);

    boolean tryClaim() {
        return state.compareAndSet(REQUESTED, IDLE);
    }

    void request() {
        while (true) {
            int current = state.getAcquire();
            if (current == CLOSED || current == REQUESTED) return;
            if (state.compareAndSet(IDLE, REQUESTED)) return;
        }
    }

    void close() {
        state.setRelease(CLOSED);
    }

    boolean requested() {
        return state.getAcquire() == REQUESTED;
    }
}
