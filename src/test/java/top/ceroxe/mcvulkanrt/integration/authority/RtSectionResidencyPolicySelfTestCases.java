package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResultTestFactory;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompiler;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetTestResources;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetIds;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtResourceSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;

import java.util.concurrent.atomic.AtomicBoolean;

/** Direct adversarial checks for the camera-prioritized G7/G8 Section working-set policy. */
final class RtSectionResidencyPolicySelfTestCases {
    private RtSectionResidencyPolicySelfTestCases() {
    }

    static void runAll() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(44L, false, false);
        try (RtAssetCompiler owner = new RtAssetCompiler(stamp -> true);
             RtAssetCompilerTestFixture fixture =
                     new RtAssetCompilerTestFixture(resources, true, false)) {
            long near = SectionPos.asLong(0, 0, 0);
            long closer = SectionPos.asLong(0, -1, 0);
            long middle = SectionPos.asLong(0, 1, 0);
            long far = SectionPos.asLong(0, 2, 0);
            RtSectionAssetIds nearIds = ids(440L);
            RtSectionAssetIds closerIds = ids(443L);
            RtSectionAssetIds middleIds = ids(441L);
            RtSectionAssetIds farIds = ids(442L);
            RtSectionResidencyPolicy policy = RtSectionResidencyPolicy.enabledForTest(
                    fixture.registry(), 2, 1_000L
            );
            AtomicBoolean releaseAccepted = new AtomicBoolean();
            AtomicBoolean evictionSafe = new AtomicBoolean(true);
            policy.installRetirementRelease((key, epoch, generation) -> releaseAccepted.get());
            policy.installEvictionSafety((key, epoch, generation) -> evictionSafe.get());
            try {
                check(policy.admission(near) == RtSectionResidencyPolicy.Admission.DEFER,
                        "residency admitted an unprioritized Section before camera authority");
                policy.observeCameraSection(0, -10, 0);

                accept(policy, built(owner, resources, fixture.registry(), middle, middleIds, 100L));
                accept(policy, built(owner, resources, fixture.registry(), far, farIds, 100L));
                check(policy.snapshot().residentMeshes() == 2
                                && policy.snapshot().retainedMeshBytes() == 200L
                                && policy.snapshot().saturated(),
                        "initial residency did not stop exactly at the injected soft limit");

                evictionSafe.set(false);
                check(policy.admission(near) == RtSectionResidencyPolicy.Admission.DEFER
                                && !policy.snapshot().evictionPending(),
                        "exact G7/G8 work guard did not block eviction");
                evictionSafe.set(true);
                check(policy.admission(near) == RtSectionResidencyPolicy.Admission.DEFER
                                && !policy.snapshot().evictionPending(),
                        "distance hysteresis allowed a boundary-churn swap");
                policy.observeCameraSection(0, -20, 0);
                check(policy.admission(near) == RtSectionResidencyPolicy.Admission.HOLD
                                && policy.snapshot().evictionPending()
                                && policy.snapshot().candidateHeld(),
                        "closer candidate did not hold behind an exact far-Section retirement");
                check(policy.admission(closer) == RtSectionResidencyPolicy.Admission.HOLD
                                && policy.snapshot().pendingEvictions() == 2
                                && policy.snapshot().heldCandidateDebt() == 2,
                        "bounded residency owner serialized independent distance swaps");

                policy.maintain();
                check(policy.snapshot().residentMeshes() == 2
                                && policy.snapshot().retainedMeshBytes() == 200L,
                        "requested retirement released direct residency before Provider acceptance");

                RtSectionContentView farView = required(fixture.registry(), far);
                policy.acceptedRetirement(
                        far, farView.levelEpoch(), farView.recordGeneration(), farIds
                );
                check(policy.snapshot().residentMeshes() == 1
                                && policy.snapshot().retainedMeshBytes() == 100L
                                && policy.snapshot().evictionPending(),
                        "exact Provider retirement acceptance did not update residency ownership");
                RtSectionContentView middleView = required(fixture.registry(), middle);
                policy.acceptedRetirement(
                        middle, middleView.levelEpoch(), middleView.recordGeneration(), middleIds
                );
                check(policy.snapshot().residentMeshes() == 0
                                && policy.snapshot().retainedMeshBytes() == 0L
                                && policy.snapshot().pendingEvictions() == 2,
                        "batched Provider acceptances left resident direct ownership");
                releaseAccepted.set(true);
                policy.maintain();
                check(policy.snapshot().evictionCompletions() == 2
                                && policy.snapshot().heldVacancyPermits() == 2
                                && policy.snapshot().generalVacancyPermits() == 0
                                && policy.snapshot().pendingEvictions() == 0,
                        "accepted retirements did not fairly close batched compiler identities");
                long unrelated = SectionPos.asLong(0, -2, 0);
                check(policy.admission(unrelated) == RtSectionResidencyPolicy.Admission.DEFER
                                && policy.snapshot().heldVacancyPermits() == 2,
                        "ordinary ready Section stole a camera-replacement vacancy");
                check(policy.pollHeldCandidate() == near
                                && policy.snapshot().heldVacancyPermits() == 1
                                && policy.pollHeldCandidate() == closer
                                && policy.snapshot().heldVacancyPermits() == 0,
                        "held candidates did not consume their replacement vacancies in order");

                acceptAlreadyAdmitted(
                        policy, built(owner, resources, fixture.registry(), near, nearIds, 100L)
                );
                acceptAlreadyAdmitted(
                        policy, built(owner, resources, fixture.registry(), closer, closerIds, 100L)
                );
                check(policy.snapshot().residentMeshes() == 2
                                && policy.snapshot().retainedMeshBytes() == 200L,
                        "near candidate did not restore the bounded working set");
                accept(policy, built(owner, resources, fixture.registry(), near, nearIds, 150L));
                check(policy.snapshot().residentMeshes() == 2
                                && policy.snapshot().retainedMeshBytes() == 250L
                                && policy.snapshot().acceptedReplacements() == 1L,
                        "same-identity update accumulated rather than replaced retained bytes");

                accept(policy, RtAssetBuildResultTestFactory.empty(
                        owner, stamp(resources, required(fixture.registry(), near)),
                        resources, nearIds
                ));
                check(policy.snapshot().residentMeshes() == 1
                                && policy.snapshot().retainedMeshBytes() == 100L
                                && policy.snapshot().acceptedEmptyRemovals() == 1L
                                && policy.snapshot().generalVacancyPermits() == 1
                                && policy.snapshot().heldVacancyPermits() == 0,
                        "accepted EMPTY did not release the exact resident identity");
                check(policy.admission(far) == RtSectionResidencyPolicy.Admission.ADMIT
                                && policy.snapshot().generalVacancyPermits() == 0,
                        "ordinary accepted removal did not expose a general vacancy");

                policy.acceptedReset();
                check(policy.snapshot().residentMeshes() == 0
                                && policy.snapshot().retainedMeshBytes() == 0L
                                && !policy.snapshot().evictionPending()
                                && !policy.snapshot().candidateHeld()
                                && !policy.snapshot().gateFailed(),
                        "accepted reset retained residency or policy debt");
            } finally {
                policy.close();
            }
            check(policy.snapshot().closed() && policy.snapshot().residentMeshes() == 0,
                    "residency close retained exact ownership");
        }
    }

    private static RtAssetBuildResult built(
            RtAssetCompiler owner,
            RtAssetResourceGeneration resources,
            RtAuthorityRegistry registry,
            long sectionKey,
            RtSectionAssetIds ids,
            long retainedBytes
    ) {
        return RtAssetBuildResultTestFactory.built(
                owner, stamp(resources, required(registry, sectionKey)), resources, ids,
                retainedBytes
        );
    }

    private static void accept(RtSectionResidencyPolicy policy, RtAssetBuildResult result) {
        try {
            check(policy.admission(result.stamp().key())
                            == RtSectionResidencyPolicy.Admission.ADMIT,
                    "expected Section was not admitted");
            policy.acceptedResult(result);
        } finally {
            result.close();
        }
    }

    private static void acceptAlreadyAdmitted(
            RtSectionResidencyPolicy policy,
            RtAssetBuildResult result
    ) {
        try {
            policy.acceptedResult(result);
        } finally {
            result.close();
        }
    }

    private static RtSectionContentView required(RtAuthorityRegistry registry, long sectionKey) {
        RtSectionContentView view = registry.sectionContentView(sectionKey);
        if (view == null || !view.ready()) {
            throw new AssertionError("fixture Section is not ready: " + sectionKey);
        }
        return view;
    }

    private static RtSnapshotTaskStamp stamp(
            RtAssetResourceGeneration resources,
            RtSectionContentView view
    ) {
        long[] keys = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] generations = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] geometry = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] shading = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] light = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] biome = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        RtDependencyStamp dependency = new RtDependencyStamp(
                view.levelEpoch(), 0L, 0L, resources.generation(), 0L, view.sectionKey(),
                keys, generations, geometry, shading, light, biome, view.sectionKey() + 1L
        );
        return new RtSnapshotTaskStamp(
                view.sectionKey() + 2L, RtAuthorityRecordKind.SECTION, view.sectionKey(),
                view.levelEpoch(), view.recordGeneration(), view.chunkGeneration(), 0L,
                new RtResourceSnapshot(0L, 0L, 0L, 0L, resources), dependency
        );
    }

    private static RtSectionAssetIds ids(long ordinal) {
        return new RtSectionAssetIds(3L << 58 | ordinal, 4L << 58 | ordinal, 1L);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
