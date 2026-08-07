package top.ceroxe.mcvulkanrt.integration.transientstate;

/** Immutable aggregate; per-kind arrays are defensively copied at the cold boundary. */
public final class RtTransientGateSnapshot {
    private final long[] currentCounts;
    private final long[] totalCounts;
    private final long[] overflowCounts;
    private final long framesStarted;
    private final long framesPublished;
    private final long framesAborted;
    private final long transitionPendingSkips;
    private final long inactiveLevelSkips;
    private final long wrongThreadAccesses;
    private final long frameSequence;
    private final long observedTransitionToken;
    private final long appliedTransitionToken;
    private final long levelEpoch;
    private final long environmentRevision;
    private final long environmentLevelEpoch;
    private final long resourceGeneration;
    private final long payloadKindMask;
    private final long currentPayloadBytes;
    private final long totalPayloadBytes;
    private final RtTransientFailureCode firstFailureCode;
    private final RtTransientFailureSite firstFailureSite;
    private final boolean levelActive;
    private final boolean frameOpen;
    private final boolean closed;
    private final boolean gateFailed;

    RtTransientGateSnapshot(
            long[] currentCounts,
            long[] totalCounts,
            long[] overflowCounts,
            long framesStarted,
            long framesPublished,
            long framesAborted,
            long transitionPendingSkips,
            long inactiveLevelSkips,
            long wrongThreadAccesses,
            long frameSequence,
            long observedTransitionToken,
            long appliedTransitionToken,
            long levelEpoch,
            long environmentRevision,
            long environmentLevelEpoch,
            long resourceGeneration,
            long payloadKindMask,
            long currentPayloadBytes,
            long totalPayloadBytes,
            RtTransientFailureCode firstFailureCode,
            RtTransientFailureSite firstFailureSite,
            boolean levelActive,
            boolean frameOpen,
            boolean closed,
            boolean gateFailed
    ) {
        this.currentCounts = currentCounts.clone();
        this.totalCounts = totalCounts.clone();
        this.overflowCounts = overflowCounts.clone();
        this.framesStarted = framesStarted;
        this.framesPublished = framesPublished;
        this.framesAborted = framesAborted;
        this.transitionPendingSkips = transitionPendingSkips;
        this.inactiveLevelSkips = inactiveLevelSkips;
        this.wrongThreadAccesses = wrongThreadAccesses;
        this.frameSequence = frameSequence;
        this.observedTransitionToken = observedTransitionToken;
        this.appliedTransitionToken = appliedTransitionToken;
        this.levelEpoch = levelEpoch;
        this.environmentRevision = environmentRevision;
        this.environmentLevelEpoch = environmentLevelEpoch;
        this.resourceGeneration = resourceGeneration;
        this.payloadKindMask = payloadKindMask;
        this.currentPayloadBytes = currentPayloadBytes;
        this.totalPayloadBytes = totalPayloadBytes;
        this.firstFailureCode = firstFailureCode;
        this.firstFailureSite = firstFailureSite;
        this.levelActive = levelActive;
        this.frameOpen = frameOpen;
        this.closed = closed;
        this.gateFailed = gateFailed;
    }

    public long currentCount(RtTransientKind kind) { return currentCounts[kind.ordinal()]; }
    public long totalCount(RtTransientKind kind) { return totalCounts[kind.ordinal()]; }
    public long overflowCount(RtTransientKind kind) { return overflowCounts[kind.ordinal()]; }
    public long framesStarted() { return framesStarted; }
    public long framesPublished() { return framesPublished; }
    public long framesAborted() { return framesAborted; }
    public long transitionPendingSkips() { return transitionPendingSkips; }
    public long inactiveLevelSkips() { return inactiveLevelSkips; }
    public long wrongThreadAccesses() { return wrongThreadAccesses; }
    public long frameSequence() { return frameSequence; }
    public long observedTransitionToken() { return observedTransitionToken; }
    public long appliedTransitionToken() { return appliedTransitionToken; }
    public long levelEpoch() { return levelEpoch; }
    public long environmentRevision() { return environmentRevision; }
    public long environmentLevelEpoch() { return environmentLevelEpoch; }
    public long resourceGeneration() { return resourceGeneration; }
    public long payloadKindMask() { return payloadKindMask; }
    public long currentPayloadBytes() { return currentPayloadBytes; }
    public long totalPayloadBytes() { return totalPayloadBytes; }
    public RtTransientFailureCode firstFailureCode() { return firstFailureCode; }
    public RtTransientFailureSite firstFailureSite() { return firstFailureSite; }
    public boolean levelActive() { return levelActive; }
    public boolean frameOpen() { return frameOpen; }
    public boolean closed() { return closed; }
    public boolean gateFailed() { return gateFailed; }

    public long totalCurrent() {
        long result = 0L;
        for (long value : currentCounts) result = saturatedAdd(result, value);
        return result;
    }

    public long totalOverflow() {
        long result = 0L;
        for (long value : overflowCounts) result = saturatedAdd(result, value);
        return result;
    }

    public long totalRecorded() {
        long result = 0L;
        for (long value : totalCounts) result = saturatedAdd(result, value);
        return result;
    }

    public long observedKindMask() {
        long result = 0L;
        for (int index = 0; index < totalCounts.length; index++) {
            if (totalCounts[index] != 0L) result |= 1L << index;
        }
        return result;
    }

    private static long saturatedAdd(long left, long right) {
        return right > Long.MAX_VALUE - left ? Long.MAX_VALUE : left + right;
    }
}
