package top.ceroxe.mcvulkanrt.integration.lifecycle;

/** Encodes G1 owner evidence into the preallocated structured trace ring. */
final class RtLifecycleRecorder {
    static final long NO_REVISION = -1L;

    private final long rendererEpoch;
    private final RtLifecycleTrace trace;

    RtLifecycleRecorder(long rendererEpoch, RtLifecycleTrace trace) {
        this.rendererEpoch = rendererEpoch;
        this.trace = java.util.Objects.requireNonNull(trace, "trace");
    }

    void startRequested() {
        record(RtLifecycleTrace.EventType.START_REQUESTED, RtLifecycleTrace.ResultCode.STARTED,
                RtLifecycleFailureCode.NONE, NO_REVISION, NO_REVISION, 0, 0, 0L, 0);
    }

    void commandQueued(RtSubmissionCommand<?> command, int queueDepth, int inFlight) {
        record(RtLifecycleTrace.EventType.COMMAND_QUEUED, RtLifecycleTrace.ResultCode.ACCEPTED,
                RtLifecycleFailureCode.NONE, command.subjectRevision(), NO_REVISION,
                queueDepth, inFlight, 0L, command.kind().traceId());
    }

    void commandRejected(
            RtSubmissionCommand.Kind kind,
            long subjectRevision,
            RtLifecycleFailureCode failure,
            int queueDepth,
            int inFlight
    ) {
        record(RtLifecycleTrace.EventType.COMMAND_REJECTED, RtLifecycleTrace.ResultCode.REJECTED,
                failure, subjectRevision, NO_REVISION, queueDepth, inFlight,
                0L, kind.traceId());
    }

    void openCompleted(
            boolean succeeded,
            RtLifecycleFailureCode failure,
            int queueDepth,
            long durationNanos,
            boolean interopAvailable
    ) {
        record(RtLifecycleTrace.EventType.OPEN_COMPLETED,
                succeeded ? RtLifecycleTrace.ResultCode.ACCEPTED : RtLifecycleTrace.ResultCode.FAILED,
                failure, NO_REVISION, NO_REVISION, queueDepth, 0, durationNanos,
                interopAvailable ? 1 : 0);
    }

    void commandCompleted(
            RtSubmissionCommand<?> command,
            long resultRevision,
            RtLifecycleTrace.ResultCode result,
            RtLifecycleFailureCode failure,
            int queueDepth,
            int inFlight
    ) {
        record(RtLifecycleTrace.EventType.COMMAND_COMPLETED, result, failure,
                command.subjectRevision(), resultRevision, queueDepth, inFlight,
                System.nanoTime() - command.enqueuedNanos(), command.kind().traceId());
    }

    void providerTerminal(
            RtLifecycleFailureCode failure,
            int queueDepth,
            int inFlight
    ) {
        record(RtLifecycleTrace.EventType.PROVIDER_TERMINAL, RtLifecycleTrace.ResultCode.FAILED,
                failure, NO_REVISION, NO_REVISION, queueDepth, inFlight, 0L, 0);
    }

    void closeRequested(int queueDepth, int inFlight) {
        record(RtLifecycleTrace.EventType.CLOSE_REQUESTED, RtLifecycleTrace.ResultCode.ACCEPTED,
                RtLifecycleFailureCode.NONE, NO_REVISION, NO_REVISION, queueDepth, inFlight,
                0L, 0);
    }

    void closeCompleted(
            boolean clean,
            RtLifecycleFailureCode failure,
            int queueDepth,
            int inFlight,
            long durationNanos
    ) {
        record(RtLifecycleTrace.EventType.CLOSE_COMPLETED,
                clean ? RtLifecycleTrace.ResultCode.CLOSED : RtLifecycleTrace.ResultCode.FAILED,
                failure, NO_REVISION, NO_REVISION, queueDepth, inFlight, durationNanos,
                clean ? 1 : 0);
    }

    void externalFailure(
            RtLifecycleFailureCode failure,
            int queueDepth,
            int inFlight
    ) {
        record(RtLifecycleTrace.EventType.WORKER_FAILURE, RtLifecycleTrace.ResultCode.FAILED,
                failure, NO_REVISION, NO_REVISION, queueDepth, inFlight, 0L, 0);
    }

    RtLifecycleTrace.Snapshot snapshot() {
        return trace.snapshot();
    }

    long overwrittenCount() {
        return trace.overwrittenCount();
    }

    long droppedCount() {
        return trace.droppedCount();
    }

    private void record(
            RtLifecycleTrace.EventType type,
            RtLifecycleTrace.ResultCode result,
            RtLifecycleFailureCode failure,
            long subjectRevision,
            long resultRevision,
            int queueDepth,
            int inFlight,
            long durationNanos,
            int flags
    ) {
        trace.record(
                type,
                result,
                failure,
                rendererEpoch,
                subjectRevision,
                resultRevision,
                queueDepth,
                inFlight,
                durationNanos,
                flags
        );
    }
}
