package top.ceroxe.mcvulkanrt.integration.lifecycle;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Single-assignment result cell that never executes caller code on the submission lane.
 *
 * <p>Normal integration polls from its own owner thread. Explicit waiting exists for
 * shutdown and mechanical tests only.</p>
 */
public final class RtCompletion<T> {
    private final CountDownLatch completed = new CountDownLatch(1);
    private volatile T result;
    private volatile Throwable failure;

    void succeed(T value) {
        result = Objects.requireNonNull(value, "completion result");
        completed.countDown();
    }

    void fail(Throwable throwable) {
        failure = Objects.requireNonNull(throwable, "completion failure");
        completed.countDown();
    }

    public boolean isDone() {
        return completed.getCount() == 0L;
    }

    public Optional<T> resultNow() {
        return isDone() && failure == null ? Optional.of(result) : Optional.empty();
    }

    public Optional<Throwable> failureNow() {
        return isDone() ? Optional.ofNullable(failure) : Optional.empty();
    }

    public T await(Duration timeout) throws InterruptedException, TimeoutException {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("completion timeout must not be negative");
        }
        final long timeoutNanos;
        try {
            timeoutNanos = timeout.toNanos();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("completion timeout is too large", overflow);
        }
        if (!completed.await(timeoutNanos, TimeUnit.NANOSECONDS)) {
            throw new TimeoutException("lifecycle completion timed out");
        }
        Throwable completedFailure = failure;
        if (completedFailure != null) {
            if (completedFailure instanceof RtLifecycleException lifecycleFailure) {
                throw lifecycleFailure;
            }
            throw new RtLifecycleException(
                    RtLifecycleFailureCode.COMMAND_FAILED,
                    completedFailure.getClass().getName() + ": " + completedFailure.getMessage()
            );
        }
        return result;
    }
}
