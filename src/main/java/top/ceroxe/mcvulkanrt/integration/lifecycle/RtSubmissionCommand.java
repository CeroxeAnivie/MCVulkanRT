package top.ceroxe.mcvulkanrt.integration.lifecycle;

import java.util.Objects;

/**
 * One immutable host command admitted to the renderer's bounded single-writer lane.
 *
 * <p>The payload is restricted by {@link Kind}; keeping the queue element independent of
 * the lifecycle owner prevents it from retaining mutable owner state through an implicit
 * outer-class reference.</p>
 */
final class RtSubmissionCommand<T> {
    private final Kind kind;
    private final Object payload;
    private final long subjectRevision;
    private final long enqueuedNanos;
    private final RtCompletion<T> completion;
    private long startedNanos;
    private boolean started;

    RtSubmissionCommand(
            Kind kind,
            Object payload,
            long subjectRevision,
            RtCompletion<T> completion
    ) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.payload = Objects.requireNonNull(payload, "payload");
        this.subjectRevision = subjectRevision;
        this.enqueuedNanos = System.nanoTime();
        this.completion = Objects.requireNonNull(completion, "completion");
    }

    Kind kind() {
        return kind;
    }

    Object payload() {
        return payload;
    }

    long subjectRevision() {
        return subjectRevision;
    }

    long enqueuedNanos() {
        return enqueuedNanos;
    }

    void markStarted(long nowNanos) {
        if (started) throw new IllegalStateException("renderer command started more than once");
        started = true;
        startedNanos = nowNanos;
    }

    @SuppressWarnings("unchecked")
    void succeed(Object result, long completedNanos) {
        requireStarted();
        completion.succeedCommand(
                (T) result,
                elapsed(enqueuedNanos, startedNanos),
                elapsed(startedNanos, completedNanos),
                completedNanos
        );
    }

    void fail(Throwable failure, long completedNanos) {
        requireStarted();
        completion.failCommand(
                failure,
                elapsed(enqueuedNanos, startedNanos),
                elapsed(startedNanos, completedNanos),
                completedNanos
        );
    }

    void failUnstarted(Throwable failure) {
        completion.fail(failure);
    }

    private void requireStarted() {
        if (!started) throw new IllegalStateException("renderer command completed before start");
    }

    private static long elapsed(long start, long end) {
        long value = end - start;
        return value < 0L ? Long.MAX_VALUE : value;
    }

    enum Kind {
        APPLY(1),
        FRAME(2),
        POLL_FRAME(3);

        private final int traceId;

        Kind(int traceId) {
            this.traceId = traceId;
        }

        int traceId() {
            return traceId;
        }
    }
}
