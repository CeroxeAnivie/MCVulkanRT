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
    private volatile boolean commandTimingAvailable;
    private long commandQueueNanos;
    private long commandExecutionNanos;
    private long commandCompletedNanos;

    void succeed(T value) {
        result = Objects.requireNonNull(value, "completion result");
        completed.countDown();
    }

    void fail(Throwable throwable) {
        failure = Objects.requireNonNull(throwable, "completion failure");
        completed.countDown();
    }

    void succeedCommand(T value, long queueNanos, long executionNanos, long completedNanos) {
        result = Objects.requireNonNull(value, "completion result");
        publishCommandTiming(queueNanos, executionNanos, completedNanos);
        completed.countDown();
    }

    void failCommand(Throwable throwable, long queueNanos, long executionNanos, long completedNanos) {
        failure = Objects.requireNonNull(throwable, "completion failure");
        publishCommandTiming(queueNanos, executionNanos, completedNanos);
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

    /** True only for work that actually entered the renderer single-writer lane. */
    public boolean commandTimingAvailable() {
        return isDone() && commandTimingAvailable;
    }

    public long commandQueueNanosNow() {
        return commandTimingAvailable() ? commandQueueNanos : 0L;
    }

    public long commandExecutionNanosNow() {
        return commandTimingAvailable() ? commandExecutionNanos : 0L;
    }

    public long commandCompletedNanosNow() {
        return commandTimingAvailable() ? commandCompletedNanos : 0L;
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

    private void publishCommandTiming(long queueNanos, long executionNanos, long completedNanos) {
        commandQueueNanos = Math.max(0L, queueNanos);
        commandExecutionNanos = Math.max(0L, executionNanos);
        commandCompletedNanos = completedNanos;
        // Volatile publication precedes CountDownLatch release; polling readers therefore never
        // observe a completed result paired with a partially written timing tuple.
        commandTimingAvailable = true;
    }
}
