package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.MCVulkanRT;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Canonical failure counter and rate limiter for best-effort Minecraft hooks.
 *
 * <p>The bridge deliberately distinguishes observation failures from required
 * scene mutations. Observation callbacks must not crash vanilla rendering,
 * while renderer-owned scene mutations are allowed to fail visibly at their
 * caller. Keeping the counter here prevents every hook owner from inventing a
 * subtly different logging policy.</p>
 */
final class RenderObservationFailures {
    private static final long LOG_INTERVAL = 64L;

    private final AtomicLong failures = new AtomicLong();

    long record() {
        return failures.incrementAndGet();
    }

    boolean shouldLog(long count) {
        return count <= 4L || count % LOG_INTERVAL == 0L;
    }

    void warn(String hookName, Throwable failure) {
        Objects.requireNonNull(hookName, "hookName");
        Objects.requireNonNull(failure, "failure");
        long count = record();
        if (shouldLog(count)) {
            MCVulkanRT.LOGGER.warn(
                    "observation hook failed: hook={}, failures={}",
                    hookName,
                    count,
                    failure
            );
        }
    }
}
