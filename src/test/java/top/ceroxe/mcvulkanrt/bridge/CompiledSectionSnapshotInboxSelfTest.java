package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Map;
import java.util.Set;

/** Locks the worker-to-render-thread latest-generation transfer contract. */
public final class CompiledSectionSnapshotInboxSelfTest {
    private CompiledSectionSnapshotInboxSelfTest() {
    }

    public static void main(String[] args) {
        reconcilesOnlyChangedPackedTargetPublications();
        SectionKey admissionKey = new SectionKey(1, 2, 3);
        AsyncRtSectionSnapshotPipeline.SourceAdmission acceptedAdmission =
                new AsyncRtSectionSnapshotPipeline.SourceAdmission(
                        admissionKey,
                        1L,
                        AsyncRtSectionSnapshotPipeline.AdmissionOutcome.ACCEPTED,
                        3
                );
        AsyncRtSectionSnapshotPipeline.SourceAdmission rejectedAdmission =
                new AsyncRtSectionSnapshotPipeline.SourceAdmission(
                        admissionKey,
                        -1L,
                        AsyncRtSectionSnapshotPipeline.AdmissionOutcome.REJECTED_CAPACITY,
                        256
                );
        require(acceptedAdmission.accepted() && !acceptedAdmission.retryRequired(),
                "accepted immutable source must transfer queue ownership");
        require(!rejectedAdmission.accepted() && rejectedAdmission.retryRequired(),
                "rejected immutable source must retain its Minecraft dirty ticket");
        expectFailure(() -> new AsyncRtSectionSnapshotPipeline.SourceAdmission(
                null,
                1L,
                AsyncRtSectionSnapshotPipeline.AdmissionOutcome.ACCEPTED,
                0
        ));
        SectionVoxelSnapshot mutationSnapshot = snapshot(admissionKey, 9);
        AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch mutationBatch =
                new AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch(
                        Map.of(admissionKey, mutationSnapshot),
                        Map.of(admissionKey, SceneUpdateBatch.sourceFlagsForBlockMutation())
                );
        require((mutationBatch.sourceFlags().get(admissionKey)
                        & SceneUpdateBatch.SOURCE_BLOCK_MUTATION) != 0,
                "async immutable snapshots must retain player-mutation authority");
        expectFailure(() -> new AsyncRtSectionSnapshotPipeline.CompletedSnapshotBatch(
                Map.of(admissionKey, mutationSnapshot),
                Map.of()
        ));
        CompiledSectionSnapshotInbox inbox = new CompiledSectionSnapshotInbox();
        SectionKey accepted = new SectionKey(3, 4, 5);
        SectionKey rejected = new SectionKey(8, 9, 10);
        SectionVoxelSnapshot first = snapshot(accepted, 1);
        SectionVoxelSnapshot latest = snapshot(accepted, 2);

        require(!inbox.publish(snapshot(rejected, 3), Set.of(accepted)), "foreign generation must be rejected");
        require(inbox.publish(first, Set.of(accepted)), "active generation must be published");
        require(inbox.publish(latest, Set.of(accepted)), "newer compilation must replace the old payload");
        require(inbox.pendingSnapshots() == 1, "only the latest accepted section is retained");
        require(inbox.hasPendingSnapshot(accepted), "read-only fallback probe must expose the queued worker payload");
        require(!inbox.hasPendingSnapshot(rejected), "read-only fallback probe must reject an absent worker payload");

        CompiledSectionSnapshotInbox.DrainResult staleDrain = inbox.drain(Set.of(rejected));
        require(staleDrain.accepted().isEmpty(), "changed generation must not consume stale work");
        require(staleDrain.examinedPending() == 1,
                "drain telemetry must count actual pending work rather than the full target");
        require(staleDrain.stalePending() == 1,
                "drain telemetry must count discarded old-generation payloads");
        require(inbox.pendingSnapshots() == 0, "changed generations must release dense payloads immediately");
        Map<SectionKey, SectionVoxelSnapshot> drained = inbox.drain(Set.of(accepted)).accepted();
        require(drained.isEmpty(), "discarded old-generation work must not be resurrected");
        require(!inbox.hasPendingSnapshot(accepted), "drain must clear the read-only fallback probe");

        CompiledSectionSnapshotInbox bounded = new CompiledSectionSnapshotInbox(2);
        SectionKey oldest = new SectionKey(1, 1, 1);
        SectionKey middle = new SectionKey(2, 2, 2);
        SectionKey newest = new SectionKey(3, 3, 3);
        Set<SectionKey> prefetch = Set.of(oldest, middle, newest);
        bounded.publish(snapshot(oldest, 1), prefetch);
        bounded.publish(snapshot(middle, 2), prefetch);
        bounded.publish(snapshot(newest, 3), prefetch);
        require(bounded.pendingSnapshots() == 2, "prefetch inbox must enforce its hard capacity");
        require(!bounded.hasPendingSnapshot(oldest), "capacity overflow must evict the oldest payload");
        require(bounded.drain(Set.of(middle, newest)).accepted().size() == 2,
                "capacity overflow must retain the newest payloads");
        System.out.println("CompiledSectionSnapshotInboxSelfTest passed");
    }

    private static void reconcilesOnlyChangedPackedTargetPublications() {
        AsyncRtSectionSnapshotPipeline pipeline = new AsyncRtSectionSnapshotPipeline(
                new ChunkSectionExtractor()
        );
        SectionKey first = new SectionKey(-3, 2, 7);
        SectionKey second = new SectionKey(4, 5, -6);
        PackedSectionMembership initial = PackedSectionMembership.canonicalDistinct(
                java.util.List.of(first, second)
        );
        require(pipeline.reconcileTarget(initial),
                "the first target publication must reconcile queued and terminal state");
        require(!pipeline.reconcileTarget(initial),
                "flush and request paths must share the same target identity without rescanning state");

        PackedSectionMembership equalSuccessor = PackedSectionMembership.canonicalDistinct(
                java.util.List.of(first, second)
        );
        require(equalSuccessor != initial && pipeline.reconcileTarget(equalSuccessor),
                "a distinct target generation must reconcile even when coverage values are equal");

        PackedSectionMembership changed = PackedSectionMembership.canonicalDistinct(
                java.util.List.of(second)
        );
        require(pipeline.reconcileTarget(changed),
                "a target membership change must cancel state outside the new publication");
        require(!pipeline.reconcileTarget(changed),
                "a stable changed generation must become the new O(1) reconciliation identity");

        pipeline.reset();
        require(pipeline.reconcileTarget(changed),
                "reset must invalidate the remembered target generation for a new world");
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key, int blockStateId) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[0] = blockStateId;
        return new SectionVoxelSnapshot(key, ids, new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION], false, false);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void expectFailure(Runnable operation) {
        try {
            operation.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("expected capture submission contract failure");
    }
}
