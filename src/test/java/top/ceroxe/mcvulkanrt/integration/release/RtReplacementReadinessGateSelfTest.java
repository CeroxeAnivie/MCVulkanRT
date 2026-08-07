package top.ceroxe.mcvulkanrt.integration.release;

/** G12 first-cutover, world-transition, fault and post-cutover stability gate. */
public final class RtReplacementReadinessGateSelfTest {
    private RtReplacementReadinessGateSelfTest() {
    }

    public static void main(String[] args) {
        waitsForCompleteQuiescentScene();
        cameraRegionMustBeComplete();
        latchesAcrossOrdinaryDynamicDebt();
        transitionRevokesBeforeNewWorldAdmission();
        semanticAndUpstreamFailuresFailClosed();
        providerReadinessIsExplicit();
        regressedEpochAndRevisionFailClosed();
        invalidEvidenceIsRejected();
        System.out.println("G12_REPLACEMENT_READINESS_PASS");
    }

    private static void waitsForCompleteQuiescentScene() {
        RtReplacementReadinessGate gate = new RtReplacementReadinessGate();
        gate.observe(evidence(1L, true, -1L, false, false, 7, 2, false, false));
        check(gate.snapshot().blockReason() == RtReplacementBlockReason.NO_ACCEPTED_SCENE,
                "missing accepted scene was not the first blocker");
        gate.observe(evidence(1L, true, 9L, false, true, 7, 2, false, false));
        check(gate.snapshot().blockReason()
                        == RtReplacementBlockReason.RESOURCE_GENERATION_PENDING,
                "resource closure blocker was lost");
        gate.observe(evidence(1L, true, 9L, true, false, 7, 2, false, false));
        check(gate.snapshot().blockReason() == RtReplacementBlockReason.CAMERA_NOT_READY,
                "camera blocker was lost");
        gate.observe(evidence(1L, true, 9L, true, true, 7, 2, false, false));
        check(gate.snapshot().blockReason() == RtReplacementBlockReason.STATIC_PIPELINE_DEBT,
                "static pipeline debt was ignored");
        gate.observe(evidence(1L, true, 9L, true, true, 0, 2, false, false));
        check(gate.snapshot().blockReason() == RtReplacementBlockReason.RESIDENCY_DEBT,
                "residency debt was ignored");
        observeQuiescent(gate, 1L, 9L,
                RtReplacementReadinessGate.REQUIRED_QUIESCENT_OBSERVATIONS - 1);
        check(!gate.snapshot().ready()
                        && gate.snapshot().blockReason()
                        == RtReplacementBlockReason.QUIESCENCE_CONFIRMATION,
                "one transient zero-debt observation admitted replacement");
        observeQuiescent(gate, 1L, 9L, 1);
        check(gate.snapshot().ready() && gate.snapshot().minimumSceneRevision() == 9L
                        && gate.snapshot().latchCount() == 1L,
                "stable complete scene did not latch replacement");
    }

    private static void latchesAcrossOrdinaryDynamicDebt() {
        RtReplacementReadinessGate gate = latchedGate(1L, 11L);
        gate.observe(evidence(1L, true, 12L, true, true, 99, 31, false, false));
        RtReplacementReadinessSnapshot snapshot = gate.snapshot();
        check(snapshot.ready() && snapshot.staticPipelineDebt() == 99
                        && snapshot.residencyDebt() == 31 && snapshot.unlatchCount() == 0L,
                "ordinary post-cutover work caused a visible fallback window");
    }

    private static void cameraRegionMustBeComplete() {
        RtReplacementReadinessGate gate = new RtReplacementReadinessGate();
        gate.observe(new RtReplacementReadinessEvidence(
                1L, true, 4L, true, true, 0, 0, false, false, false
        ));
        check(gate.snapshot().blockReason() == RtReplacementBlockReason.CAMERA_REGION_NOT_READY,
                "incomplete camera region was not a distinct cutover blocker");
    }

    private static void transitionRevokesBeforeNewWorldAdmission() {
        RtReplacementReadinessGate gate = latchedGate(1L, 17L);
        gate.levelTransitionObserved();
        check(!gate.snapshot().ready()
                        && gate.snapshot().blockReason() == RtReplacementBlockReason.LEVEL_TRANSITION
                        && gate.snapshot().unlatchCount() == 1L,
                "world transition retained the old-world cutover latch");
        gate.observe(evidence(2L, false, -1L, false, false, 0, 0, false, false));
        check(gate.snapshot().blockReason() == RtReplacementBlockReason.LEVEL_INACTIVE,
                "inactive nonzero epoch was not accepted as a normal transition state");
        observeQuiescent(gate, 3L, 21L,
                RtReplacementReadinessGate.REQUIRED_QUIESCENT_OBSERVATIONS);
        check(gate.snapshot().ready() && gate.snapshot().levelEpoch() == 3L
                        && gate.snapshot().minimumSceneRevision() == 21L,
                "new world did not require an independent complete cutover");
    }

    private static void semanticAndUpstreamFailuresFailClosed() {
        RtReplacementReadinessGate semantic = latchedGate(1L, 3L);
        semantic.observe(evidence(1L, true, 4L, true, true, 0, 0, true, false));
        check(!semantic.snapshot().ready()
                        && semantic.snapshot().blockReason() == RtReplacementBlockReason.SEMANTIC_BLOCKED
                        && !semantic.snapshot().gateFailed(),
                "semantic blocker was treated as success or terminal corruption");

        RtReplacementReadinessGate failed = latchedGate(1L, 3L);
        failed.observe(evidence(1L, true, 4L, true, true, 0, 0, false, true));
        check(failed.snapshot().gateFailed()
                        && failed.snapshot().blockReason() == RtReplacementBlockReason.UPSTREAM_FAILED,
                "upstream failure did not freeze replacement");
    }

    private static void providerReadinessIsExplicit() {
        RtReplacementReadinessGate starting = new RtReplacementReadinessGate();
        starting.observe(new RtReplacementReadinessEvidence(
                1L, true, 4L, true, true, 0, 0, false, false, true, false, false
        ));
        check(starting.snapshot().blockReason() == RtReplacementBlockReason.PROVIDER_NOT_READY,
                "Provider startup was not a distinct readiness blocker");

        RtReplacementReadinessGate failed = new RtReplacementReadinessGate();
        failed.observe(new RtReplacementReadinessEvidence(
                1L, true, 4L, true, true, 0, 0, false, false, true, false, true
        ));
        check(failed.snapshot().gateFailed()
                        && failed.snapshot().blockReason() == RtReplacementBlockReason.PROVIDER_FAILED,
                "Provider failure did not freeze replacement");
    }

    private static void regressedEpochAndRevisionFailClosed() {
        RtReplacementReadinessGate epoch = latchedGate(2L, 8L);
        epoch.observe(evidence(1L, true, 9L, true, true, 0, 0, false, false));
        check(epoch.snapshot().gateFailed()
                        && epoch.snapshot().blockReason() == RtReplacementBlockReason.INVALID_EVIDENCE,
                "regressed level epoch escaped fail-closed");

        RtReplacementReadinessGate revision = latchedGate(2L, 8L);
        revision.observe(evidence(2L, true, 7L, true, true, 0, 0, false, false));
        check(revision.snapshot().gateFailed(), "regressed accepted revision escaped fail-closed");
    }

    private static void invalidEvidenceIsRejected() {
        try {
            evidence(-1L, false, -1L, false, false, 0, 0, false, false);
            throw new AssertionError("negative epoch was accepted");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
        try {
            evidence(1L, true, 0L, true, true, -1, 0, false, false);
            throw new AssertionError("negative debt was accepted");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static RtReplacementReadinessGate latchedGate(long epoch, long revision) {
        RtReplacementReadinessGate gate = new RtReplacementReadinessGate();
        observeQuiescent(gate, epoch, revision,
                RtReplacementReadinessGate.REQUIRED_QUIESCENT_OBSERVATIONS);
        check(gate.snapshot().ready(), "test setup did not latch replacement");
        return gate;
    }

    private static void observeQuiescent(
            RtReplacementReadinessGate gate,
            long epoch,
            long revision,
            int count
    ) {
        for (int index = 0; index < count; index++) {
            gate.observe(evidence(epoch, true, revision, true, true, 0, 0, false, false));
        }
    }

    private static RtReplacementReadinessEvidence evidence(
            long epoch,
            boolean active,
            long revision,
            boolean resources,
            boolean camera,
            int staticDebt,
            int residencyDebt,
            boolean semanticBlocked,
            boolean upstreamFailed
    ) {
        return new RtReplacementReadinessEvidence(
                epoch, active, revision, resources, camera, staticDebt, residencyDebt,
                semanticBlocked, upstreamFailed);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
