package top.ceroxe.mcvulkanrt.integration.environment;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Persistent G11 owner for one atomically published frame environment.
 *
 * <p>The writer mutates only the non-published slot. A positive slot stamp followed by the
 * volatile published revision is the release boundary; cold readers retry if that slot is reused
 * before their copy completes. No mutable Minecraft object crosses this boundary.</p>
 */
public final class RtFrameEnvironmentOwner {
    // Two slots: per-slot metadata 28 B, camera 98 B, fog 52 B, lightmap 73 B,
    // sky 57 B, weather 16 B. This is a logical primitive payload count, not JVM layout.
    public static final long LOGICAL_PRIMITIVE_BYTES = 648L;
    private static final long UNBOUND_THREAD = -1L;
    private static final int MAX_SNAPSHOT_RETRIES = 64;

    private final RtFrameEnvironmentSlot[] slots = {
            new RtFrameEnvironmentSlot(), new RtFrameEnvironmentSlot()
    };
    private final RtFrameEnvironmentCapture capture = new RtFrameEnvironmentCapture(this);
    private final AtomicLong snapshotRetries = new AtomicLong();

    private volatile long observedTransitionToken;
    private volatile long appliedTransitionToken;
    private volatile long levelEpoch;
    private volatile long publishedRevision;
    private volatile long ownerThreadId = UNBOUND_THREAD;
    private volatile RtFrameEnvironmentFailureCode firstFailureCode =
            RtFrameEnvironmentFailureCode.NONE;
    private volatile String firstFailureType = "";
    private volatile boolean levelActive;
    private volatile boolean closed;
    private volatile boolean gateFailed;

    private long captureAttempts;
    private long framesPublished;
    private long transitionPendingSkips;
    private long inactiveLevelSkips;
    private long staleCommitSkips;
    private long invalidCaptures;
    private long incompleteCaptures;
    private long duplicateComponents;
    private long wrongThreadCaptures;
    private long reentrantCaptures;
    private long abortedCaptures;

    public void observeLevelTransition(long token) {
        if (closed) {
            fail(RtFrameEnvironmentFailureCode.CLOSED_OWNER_ACCESS, "");
            return;
        }
        long previous = observedTransitionToken;
        if (token <= 0L || token <= previous) {
            fail(RtFrameEnvironmentFailureCode.INVALID_TRANSITION, "");
            return;
        }
        observedTransitionToken = token;
    }

    public void applyLevelTransition(long token, long epoch, boolean active) {
        if (closed) {
            fail(RtFrameEnvironmentFailureCode.CLOSED_OWNER_ACCESS, "");
            return;
        }
        long applied = appliedTransitionToken;
        if (token <= applied || token > observedTransitionToken || epoch <= levelEpoch) {
            fail(RtFrameEnvironmentFailureCode.INVALID_TRANSITION, "");
            return;
        }
        levelEpoch = epoch;
        levelActive = active;
        appliedTransitionToken = token;
    }

    public RtFrameEnvironmentCapture beginCapture() {
        captureAttempts++;
        long currentThreadId = Thread.currentThread().threadId();
        long boundThreadId = ownerThreadId;
        if (boundThreadId == UNBOUND_THREAD) {
            ownerThreadId = currentThreadId;
        } else if (boundThreadId != currentThreadId) {
            wrongThreadCaptures++;
            fail(RtFrameEnvironmentFailureCode.WRONG_THREAD, "");
            return null;
        }
        if (closed) {
            fail(RtFrameEnvironmentFailureCode.CLOSED_OWNER_ACCESS, "");
            return null;
        }
        if (capture.isOpen()) {
            reentrantCaptures++;
            fail(RtFrameEnvironmentFailureCode.REENTRANT_CAPTURE, "");
            return null;
        }
        long observed = observedTransitionToken;
        long applied = appliedTransitionToken;
        if (observed == 0L || observed != applied) {
            transitionPendingSkips++;
            return null;
        }
        long epoch = levelEpoch;
        if (!levelActive || epoch <= 0L) {
            inactiveLevelSkips++;
            return null;
        }
        long revision = publishedRevision + 1L;
        if (revision <= 0L) {
            fail(RtFrameEnvironmentFailureCode.REVISION_EXHAUSTED, "");
            return null;
        }
        RtFrameEnvironmentSlot target = slots[(int) (revision & 1L)];
        // A negative stamp prevents a slow cold reader from accepting a slot while it is reused.
        target.stamp = -revision;
        capture.open(target, revision, applied, epoch);
        return capture;
    }

    public RtFrameEnvironmentSnapshot latestSnapshot() {
        for (int retry = 0; retry < MAX_SNAPSHOT_RETRIES; retry++) {
            long observed = observedTransitionToken;
            long applied = appliedTransitionToken;
            long epoch = levelEpoch;
            if (closed || !levelActive || observed == 0L || observed != applied) return null;
            long revision = publishedRevision;
            if (revision <= 0L) return null;
            RtFrameEnvironmentSlot slot = slots[(int) (revision & 1L)];
            if (slot.stamp != revision) {
                snapshotRetries.incrementAndGet();
                continue;
            }
            RtFrameEnvironmentSnapshot snapshot = RtFrameEnvironmentSnapshot.copyOf(slot, revision);
            if (slot.stamp == revision && publishedRevision == revision
                    && observedTransitionToken == observed && appliedTransitionToken == applied
                    && levelEpoch == epoch && levelActive && !closed
                    && snapshot.transitionToken() == applied && snapshot.levelEpoch() == epoch) {
                return snapshot;
            }
            snapshotRetries.incrementAndGet();
        }
        return null;
    }

    public RtFrameEnvironmentGateSnapshot gateSnapshot() {
        long revision = publishedRevision;
        boolean current = !closed && levelActive
                && observedTransitionToken != 0L
                && observedTransitionToken == appliedTransitionToken;
        int componentMask = current && revision > 0L
                ? slots[(int) (revision & 1L)].componentMask : 0;
        return new RtFrameEnvironmentGateSnapshot(
                captureAttempts, framesPublished, transitionPendingSkips, inactiveLevelSkips,
                staleCommitSkips, invalidCaptures, incompleteCaptures, duplicateComponents,
                wrongThreadCaptures, reentrantCaptures, abortedCaptures, snapshotRetries.get(),
                observedTransitionToken, appliedTransitionToken, levelEpoch, revision,
                componentMask, ownerThreadId, firstFailureCode, firstFailureType,
                levelActive, capture.isOpen(), closed, gateFailed
        );
    }

    public boolean hasPublishedFrame() {
        return framesPublished != 0L;
    }

    public boolean hasFailed() {
        return gateFailed;
    }

    public void markExternalFailure(Throwable failure) {
        String failureType = failure == null ? "unknown" : failure.getClass().getName();
        fail(RtFrameEnvironmentFailureCode.EXTERNAL_FAILURE, failureType);
        abort(capture);
    }

    public void close() {
        if (closed) return;
        abort(capture);
        levelActive = false;
        closed = true;
    }

    boolean commit(RtFrameEnvironmentCapture writer) {
        if (writer != capture || !writer.isOpen()) {
            recordClosedOwnerAccess();
            return false;
        }
        if (Thread.currentThread().threadId() != ownerThreadId) {
            wrongThreadCaptures++;
            fail(RtFrameEnvironmentFailureCode.WRONG_THREAD, "");
            abort(writer);
            return false;
        }
        if (writer.invalid()) {
            invalidCaptures++;
            fail(RtFrameEnvironmentFailureCode.INVALID_COMPONENT, "");
            writer.closeCapture();
            return false;
        }
        if (writer.componentMask() != RtFrameEnvironmentCapture.COMPLETE_COMPONENT_MASK) {
            incompleteCaptures++;
            fail(RtFrameEnvironmentFailureCode.INCOMPLETE_CAPTURE, "");
            writer.closeCapture();
            return false;
        }
        if (closed || !levelActive
                || writer.transitionToken() != observedTransitionToken
                || writer.transitionToken() != appliedTransitionToken
                || writer.levelEpoch() != levelEpoch) {
            staleCommitSkips++;
            writer.closeCapture();
            return false;
        }
        RtFrameEnvironmentSlot target = writer.target();
        target.transitionToken = writer.transitionToken();
        target.levelEpoch = writer.levelEpoch();
        target.componentMask = writer.componentMask();
        long revision = writer.revision();
        // stamp release publishes every component; revision release makes this slot discoverable.
        target.stamp = revision;
        publishedRevision = revision;
        framesPublished++;
        writer.closeCapture();
        return true;
    }

    void abort(RtFrameEnvironmentCapture writer) {
        if (writer != capture || !writer.isOpen()) return;
        if (writer.invalid()) {
            invalidCaptures++;
            fail(RtFrameEnvironmentFailureCode.INVALID_COMPONENT, "");
        } else {
            abortedCaptures++;
        }
        writer.closeCapture();
    }

    void recordDuplicateComponent() {
        duplicateComponents++;
    }

    void recordClosedOwnerAccess() {
        fail(RtFrameEnvironmentFailureCode.CLOSED_OWNER_ACCESS, "");
    }

    private void fail(RtFrameEnvironmentFailureCode code, String failureType) {
        gateFailed = true;
        if (firstFailureCode == RtFrameEnvironmentFailureCode.NONE) {
            firstFailureType = failureType;
            firstFailureCode = code;
        }
    }
}
