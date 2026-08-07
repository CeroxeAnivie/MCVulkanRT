package top.ceroxe.mcvulkanrt.integration.release;

/**
 * G12 owner that delays the first swapchain replacement until the static Minecraft scene has
 * converged. Once latched for an epoch, ordinary bounded update debt is allowed: revision gating,
 * rather than visible fallback flicker, owns subsequent world changes.
 */
public final class RtReplacementReadinessGate {
    static final int REQUIRED_QUIESCENT_OBSERVATIONS = 3;

    private volatile RtReplacementReadinessSnapshot published = initial();
    private long observations;
    private long levelTransitions;
    private long latchCount;
    private long unlatchCount;
    private long quiescentObservations;
    private int maximumStaticPipelineDebt;
    private int maximumResidencyDebt;
    private long levelEpoch;
    private long minimumSceneRevision = -1L;
    private int consecutiveQuiescentObservations;
    private boolean latched;
    private boolean gateFailed;
    private boolean transitionPending;

    public synchronized void observe(RtReplacementReadinessEvidence evidence) {
        if (evidence == null) {
            publish(0, 0, RtReplacementBlockReason.EVIDENCE_UNAVAILABLE);
            return;
        }
        observations = increment(observations);
        maximumStaticPipelineDebt = Math.max(
                maximumStaticPipelineDebt, evidence.staticPipelineDebt());
        maximumResidencyDebt = Math.max(maximumResidencyDebt, evidence.residencyDebt());

        if (!evidence.levelActive()) {
            resetLatch();
            levelEpoch = 0L;
            publish(evidence.staticPipelineDebt(), evidence.residencyDebt(),
                    RtReplacementBlockReason.LEVEL_INACTIVE);
            return;
        }
        if (evidence.levelEpoch() == 0L || evidence.levelEpoch() < levelEpoch) {
            fail(evidence.staticPipelineDebt(), evidence.residencyDebt());
            return;
        }
        if (evidence.levelEpoch() != levelEpoch) {
            resetLatch();
            levelEpoch = evidence.levelEpoch();
            if (transitionPending) transitionPending = false;
            else levelTransitions = increment(levelTransitions);
        }
        if (gateFailed || evidence.upstreamFailed()) {
            gateFailed = true;
            resetLatch();
            publish(evidence.staticPipelineDebt(), evidence.residencyDebt(),
                    RtReplacementBlockReason.UPSTREAM_FAILED);
            return;
        }
        if (evidence.providerFailed()) {
            gateFailed = true;
            resetLatch();
            publish(evidence.staticPipelineDebt(), evidence.residencyDebt(),
                    RtReplacementBlockReason.PROVIDER_FAILED);
            return;
        }
        if (!evidence.providerReady()) {
            resetLatch();
            publish(evidence.staticPipelineDebt(), evidence.residencyDebt(),
                    RtReplacementBlockReason.PROVIDER_NOT_READY);
            return;
        }
        if (evidence.semanticBlocked()) {
            resetLatch();
            publish(evidence.staticPipelineDebt(), evidence.residencyDebt(),
                    RtReplacementBlockReason.SEMANTIC_BLOCKED);
            return;
        }
        if (latched) {
            if (evidence.acceptedSceneRevision() < minimumSceneRevision) {
                fail(evidence.staticPipelineDebt(), evidence.residencyDebt());
            } else {
                publish(evidence.staticPipelineDebt(), evidence.residencyDebt(),
                        RtReplacementBlockReason.NONE);
            }
            return;
        }

        RtReplacementBlockReason reason = initialBlocker(evidence);
        if (reason != RtReplacementBlockReason.NONE) {
            consecutiveQuiescentObservations = 0;
            publish(evidence.staticPipelineDebt(), evidence.residencyDebt(), reason);
            return;
        }
        quiescentObservations = increment(quiescentObservations);
        consecutiveQuiescentObservations++;
        if (consecutiveQuiescentObservations >= REQUIRED_QUIESCENT_OBSERVATIONS) {
            latched = true;
            latchCount = increment(latchCount);
            minimumSceneRevision = evidence.acceptedSceneRevision();
            publish(0, 0, RtReplacementBlockReason.NONE);
        } else {
            publish(0, 0, RtReplacementBlockReason.QUIESCENCE_CONFIRMATION);
        }
    }

    /** Immediately closes the old-world cutover window before queued transition work is drained. */
    public synchronized void levelTransitionObserved() {
        levelTransitions = increment(levelTransitions);
        resetLatch();
        levelEpoch = 0L;
        transitionPending = true;
        publish(0, 0, RtReplacementBlockReason.LEVEL_TRANSITION);
    }

    public RtReplacementReadinessSnapshot snapshot() {
        return published;
    }

    private RtReplacementBlockReason initialBlocker(RtReplacementReadinessEvidence evidence) {
        if (evidence.acceptedSceneRevision() < 0L) {
            return RtReplacementBlockReason.NO_ACCEPTED_SCENE;
        }
        if (!evidence.resourceGenerationReady()) {
            return RtReplacementBlockReason.RESOURCE_GENERATION_PENDING;
        }
        if (!evidence.cameraReady()) return RtReplacementBlockReason.CAMERA_NOT_READY;
        if (!evidence.cameraRegionReady()) return RtReplacementBlockReason.CAMERA_REGION_NOT_READY;
        if (evidence.staticPipelineDebt() != 0) {
            return RtReplacementBlockReason.STATIC_PIPELINE_DEBT;
        }
        if (evidence.residencyDebt() != 0) return RtReplacementBlockReason.RESIDENCY_DEBT;
        return RtReplacementBlockReason.NONE;
    }

    private void resetLatch() {
        if (latched) unlatchCount = increment(unlatchCount);
        latched = false;
        minimumSceneRevision = -1L;
        consecutiveQuiescentObservations = 0;
    }

    private void fail(int staticDebt, int residencyDebt) {
        gateFailed = true;
        resetLatch();
        publish(staticDebt, residencyDebt, RtReplacementBlockReason.INVALID_EVIDENCE);
    }

    private void publish(int staticDebt, int residencyDebt, RtReplacementBlockReason reason) {
        published = new RtReplacementReadinessSnapshot(
                observations, levelTransitions, latchCount, unlatchCount, quiescentObservations,
                maximumStaticPipelineDebt, maximumResidencyDebt, levelEpoch,
                minimumSceneRevision, consecutiveQuiescentObservations,
                staticDebt, residencyDebt, reason, latched, gateFailed);
    }

    private static RtReplacementReadinessSnapshot initial() {
        return new RtReplacementReadinessSnapshot(
                0L, 0L, 0L, 0L, 0L, 0, 0, 0L, -1L, 0, 0, 0,
                RtReplacementBlockReason.EVIDENCE_UNAVAILABLE, false, false);
    }

    private static long increment(long value) {
        return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1L;
    }
}
