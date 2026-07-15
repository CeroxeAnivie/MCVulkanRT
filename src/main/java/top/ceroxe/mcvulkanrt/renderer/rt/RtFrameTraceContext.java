package top.ceroxe.mcvulkanrt.renderer.rt;

/**
 * Render-thread trace propagation from renderer admission to native publication.
 *
 * <p>This uses primitive state rather than an allocation-heavy scope because a
 * transaction can occur every frame at 1000+ FPS. Asynchronous CPU/BLAS work
 * retains its own generation contracts and must not inherit this trace.</p>
 */
public final class RtFrameTraceContext {
    private static final long NO_TRACE = -1L;
    private static final ThreadLocal<Long> ACTIVE_TRACE = ThreadLocal.withInitial(() -> NO_TRACE);

    private RtFrameTraceContext() {
    }

    public static long enter(long traceId) {
        if (traceId <= 0L) {
            throw new IllegalArgumentException("traceId must be positive");
        }
        long previous = ACTIVE_TRACE.get();
        ACTIVE_TRACE.set(traceId);
        return previous;
    }

    public static void restore(long previousTraceId) {
        if (previousTraceId < NO_TRACE) {
            throw new IllegalArgumentException("previousTraceId must be -1 or greater");
        }
        ACTIVE_TRACE.set(previousTraceId);
    }

    public static long activeTraceId() {
        return ACTIVE_TRACE.get();
    }
}
