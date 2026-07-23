package top.ceroxe.mcvulkanrt.minecraft.diagnostics;

/**
 * Process-local monotonic time domain shared by bridge capture, workers, and diagnostics.
 *
 * <p>{@link System#nanoTime()} is allowed to be negative because its origin is arbitrary. Bridge
 * records intentionally reject negative timestamps, so publishing the raw value would create a
 * machine-uptime-dependent failure. Subtracting one process origin preserves elapsed-time ordering
 * (including the specified {@code nanoTime} wrap behavior) while keeping bridge timestamps
 * non-negative for any realistic process lifetime.</p>
 */
public final class McBridgeClock {
    private static final long ORIGIN_NANOS = System.nanoTime();

    private McBridgeClock() {
    }

    public static long nowNanos() {
        long elapsed = System.nanoTime() - ORIGIN_NANOS;
        if (elapsed < 0L) {
            // This requires more than 2^63 ns of process lifetime (~292 years), or a broken JVM
            // monotonic clock. Failing here preserves causality instead of publishing bad order.
            throw new IllegalStateException("bridge monotonic clock range exhausted");
        }
        return elapsed;
    }
}
