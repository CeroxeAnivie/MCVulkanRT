package top.ceroxe.mcvulkanrt.renderer.orchestration.takeover;

import top.ceroxe.mcvulkanrt.renderer.RendererUpdateLoop;
import top.ceroxe.mcvulkanrt.renderer.presentation.RtScenePresentationGate;
import top.ceroxe.mcvulkanrt.renderer.rt.RtSceneReadiness;
import top.ceroxe.mcvulkanrt.renderer.rt.pipeline.RtFrameSnapshot;

import java.util.Objects;

/**
 * Stateful admission history for a single visual ownership path.
 *
 * <p>A scene may be geometrically valid while the next shared frame is stale.
 * This tracker owns only that temporal proof. It neither submits Vulkan work
 * nor changes presentation targets, which keeps an admission failure local to
 * its state history.</p>
 */
public final class RtVisualStabilityTracker {
    public static final String WAITING_FOR_STABLE_READY_FRAMES_REASON =
            "visualOutputWaitingForStableReadyFrames";
    public static final String WAITING_FOR_FRESH_FRAME_REASON =
            "visualOutputWaitingForFreshStableFrame";
    private static final String TRANSIENT_UNREADY_EXHAUSTED_REASON =
            "visualOutputTransientUnreadyExhausted";
    public static final String TRANSIENT_UNREADY_GRACE_REASON =
            "visualOutputTransientUnreadyGrace";
    private static final String SEQUENCE_REGRESSED_REASON =
            "visualOutputFrameSequenceRegressed";

    private final int requiredStableFrames;
    private final int maxTransientUnreadyFrames;
    private long lastAcceptedSequence = -1L;
    private long lastAcceptedBuiltRevision = -1L;
    private int stableFrames;
    private int transientUnreadyFrames;

    public RtVisualStabilityTracker(int requiredStableFrames, int maxTransientUnreadyFrames) {
        if (requiredStableFrames <= 0) {
            throw new IllegalArgumentException("requiredStableFrames must be positive");
        }
        if (maxTransientUnreadyFrames < 0) {
            throw new IllegalArgumentException("maxTransientUnreadyFrames must not be negative");
        }
        this.requiredStableFrames = requiredStableFrames;
        this.maxTransientUnreadyFrames = maxTransientUnreadyFrames;
    }

    public synchronized Decision evaluate(
            RtFrameSnapshot snapshot,
            RtScenePresentationGate.Decision sceneDecision,
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            boolean visualOutputCandidate
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        return evaluate(snapshot.frameStateSequence(), sceneDecision, sceneReadiness, rendererBacklog, visualOutputCandidate);
    }

    public synchronized Decision evaluate(
            long frameStateSequence,
            RtScenePresentationGate.Decision sceneDecision,
            RtSceneReadiness sceneReadiness,
            RendererUpdateLoop.BacklogSnapshot rendererBacklog,
            boolean visualOutputCandidate
    ) {
        if (frameStateSequence < 0L) {
            throw new IllegalArgumentException("frameStateSequence must not be negative");
        }
        Objects.requireNonNull(sceneDecision, "sceneDecision");
        Objects.requireNonNull(sceneReadiness, "sceneReadiness");
        Objects.requireNonNull(rendererBacklog, "rendererBacklog");
        if (!visualOutputCandidate) {
            resetHard();
            return Decision.rejected(sceneDecision.reason(), stableFrames, requiredStableFrames);
        }
        if (sceneDecision.accepted() && RtForegroundSectionEpoch.READY_REASON.equals(sceneDecision.reason())) {
            return acceptVerifiedForegroundEpoch(frameStateSequence, sceneReadiness);
        }
        if (!sceneDecision.accepted()) {
            return handleUnreadyScene(frameStateSequence, sceneDecision, sceneReadiness, rendererBacklog);
        }
        if (!RtSceneReadiness.READY_REASON.equals(sceneDecision.reason())) {
            return handleAcceptedNonStrictScene(frameStateSequence, sceneDecision.reason(), sceneReadiness);
        }
        transientUnreadyFrames = 0;
        if (frameStateSequence < lastAcceptedSequence) {
            resetHard();
            return Decision.rejected(SEQUENCE_REGRESSED_REASON, stableFrames, requiredStableFrames);
        }
        if (frameStateSequence == lastAcceptedSequence) {
            return stableFrames >= requiredStableFrames
                    ? Decision.accepted(stableFrames, requiredStableFrames)
                    : Decision.rejected(WAITING_FOR_FRESH_FRAME_REASON, stableFrames, requiredStableFrames);
        }
        if (lastAcceptedBuiltRevision >= 0L && sceneReadiness.builtRevision() < lastAcceptedBuiltRevision) {
            resetHard();
        }
        lastAcceptedSequence = frameStateSequence;
        lastAcceptedBuiltRevision = sceneReadiness.builtRevision();
        stableFrames++;
        return stableFrames >= requiredStableFrames
                ? Decision.accepted(stableFrames, requiredStableFrames)
                : Decision.rejected(WAITING_FOR_STABLE_READY_FRAMES_REASON, stableFrames, requiredStableFrames);
    }

    private Decision acceptVerifiedForegroundEpoch(long sequence, RtSceneReadiness readiness) {
        if (sequence < lastAcceptedSequence) {
            resetHard();
            return Decision.rejected(SEQUENCE_REGRESSED_REASON, stableFrames, requiredStableFrames);
        }
        lastAcceptedSequence = sequence;
        lastAcceptedBuiltRevision = readiness.builtRevision();
        stableFrames = requiredStableFrames;
        transientUnreadyFrames = 0;
        return Decision.accepted(RtForegroundSectionEpoch.READY_REASON, stableFrames, requiredStableFrames);
    }

    private Decision handleAcceptedNonStrictScene(long sequence, String reason, RtSceneReadiness readiness) {
        if (sequence < lastAcceptedSequence) {
            resetHard();
            return Decision.rejected(SEQUENCE_REGRESSED_REASON, stableFrames, requiredStableFrames);
        }
        if (lastAcceptedBuiltRevision >= 0L && readiness.builtRevision() >= 0L
                && readiness.builtRevision() < lastAcceptedBuiltRevision) {
            resetHard();
            return Decision.rejected(reason, stableFrames, requiredStableFrames);
        }
        if (sequence == lastAcceptedSequence) {
            return stableFrames >= requiredStableFrames
                    ? Decision.rejected(TRANSIENT_UNREADY_GRACE_REASON + ":" + reason, stableFrames, requiredStableFrames)
                    : Decision.rejected(WAITING_FOR_FRESH_FRAME_REASON, stableFrames, requiredStableFrames);
        }
        lastAcceptedSequence = sequence;
        lastAcceptedBuiltRevision = readiness.builtRevision();
        stableFrames++;
        transientUnreadyFrames = 0;
        return stableFrames >= requiredStableFrames
                ? Decision.accepted(reason, stableFrames, requiredStableFrames)
                : Decision.rejected(WAITING_FOR_STABLE_READY_FRAMES_REASON + ":" + reason, stableFrames, requiredStableFrames);
    }

    private Decision handleUnreadyScene(
            long sequence,
            RtScenePresentationGate.Decision sceneDecision,
            RtSceneReadiness readiness,
            RendererUpdateLoop.BacklogSnapshot backlog
    ) {
        if (sequence < lastAcceptedSequence) {
            resetHard();
            return Decision.rejected(SEQUENCE_REGRESSED_REASON, stableFrames, requiredStableFrames);
        }
        if (lastAcceptedBuiltRevision >= 0L && readiness.builtRevision() >= 0L
                && readiness.builtRevision() < lastAcceptedBuiltRevision) {
            resetHard();
            return Decision.rejected(sceneDecision.reason(), stableFrames, requiredStableFrames);
        }
        if (isTransientUnready(sceneDecision, readiness, backlog)) {
            return handleTransientUnready(sceneDecision.reason());
        }
        resetHard();
        return Decision.rejected(sceneDecision.reason(), stableFrames, requiredStableFrames);
    }

    private Decision handleTransientUnready(String reason) {
        if (stableFrames >= requiredStableFrames) {
            if (transientUnreadyFrames >= maxTransientUnreadyFrames) {
                resetHard();
                return Decision.rejected(TRANSIENT_UNREADY_EXHAUSTED_REASON, stableFrames, requiredStableFrames);
            }
            transientUnreadyFrames++;
            return Decision.rejected(TRANSIENT_UNREADY_GRACE_REASON + ":" + reason, stableFrames, requiredStableFrames);
        }
        if (stableFrames <= 0 || transientUnreadyFrames >= maxTransientUnreadyFrames) {
            resetHard();
            return Decision.rejected(TRANSIENT_UNREADY_EXHAUSTED_REASON, stableFrames, requiredStableFrames);
        }
        transientUnreadyFrames++;
        return Decision.rejected(TRANSIENT_UNREADY_GRACE_REASON + ":" + reason, stableFrames, requiredStableFrames);
    }

    private static boolean isTransientUnready(
            RtScenePresentationGate.Decision sceneDecision,
            RtSceneReadiness readiness,
            RendererUpdateLoop.BacklogSnapshot backlog
    ) {
        return readiness.worldTlasReady()
                && readiness.hasWorldInstances()
                && !backlog.hasUnaccountedRtCoverageGap(readiness.builtSectionInstances(), readiness.pendingRtSectionBuilds())
                && !RtSceneReadiness.WORLD_TLAS_NOT_READY_REASON.equals(sceneDecision.reason())
                && !RtSceneReadiness.WORLD_TLAS_HAS_NO_WORLD_GEOMETRY_REASON.equals(sceneDecision.reason())
                && !"rtFrameTooSparse".equals(sceneDecision.reason());
    }

    public synchronized void resetHard() {
        lastAcceptedSequence = -1L;
        lastAcceptedBuiltRevision = -1L;
        stableFrames = 0;
        transientUnreadyFrames = 0;
    }

    public record Decision(boolean accepted, String reason, int stableFrames, int requiredStableFrames) {
        public Decision {
            reason = Objects.requireNonNull(reason, "reason");
            if (stableFrames < 0) {
                throw new IllegalArgumentException("stableFrames must not be negative");
            }
            if (requiredStableFrames <= 0) {
                throw new IllegalArgumentException("requiredStableFrames must be positive");
            }
        }

        public static Decision accepted(int stableFrames, int requiredStableFrames) {
            return new Decision(true, RtSceneReadiness.READY_REASON, stableFrames, requiredStableFrames);
        }

        public static Decision accepted(String reason, int stableFrames, int requiredStableFrames) {
            return new Decision(true, reason, stableFrames, requiredStableFrames);
        }

        public static Decision rejected(String reason, int stableFrames, int requiredStableFrames) {
            return new Decision(false, reason, stableFrames, requiredStableFrames);
        }

        public String asLogFragment() {
            return "visualStability{accepted=" + accepted + ", reason=" + reason
                    + ", stableFrames=" + stableFrames + ", requiredStableFrames=" + requiredStableFrames + "}";
        }
    }
}
