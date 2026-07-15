package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Map;
import java.util.Set;

/** Locks the worker-to-render-thread latest-generation transfer contract. */
public final class CompiledSectionSnapshotInboxSelfTest {
    private CompiledSectionSnapshotInboxSelfTest() {
    }

    public static void main(String[] args) {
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
                "drain telemetry must expose the retained old-generation payload");
        require(inbox.pendingSnapshots() == 1, "filtered work remains available to its owning generation");
        Map<SectionKey, SectionVoxelSnapshot> drained = inbox.drain(Set.of(accepted)).accepted();
        require(drained.size() == 1 && drained.get(accepted).blockStateIds()[0] == 2,
                "drain must transfer the latest immutable payload");
        require(inbox.pendingSnapshots() == 0, "drain must release the inbox reference");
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
        require(bounded.drain(Set.of(oldest)).accepted().isEmpty(), "capacity overflow must evict the oldest payload");
        require(bounded.drain(Set.of(middle, newest)).accepted().size() == 2,
                "capacity overflow must retain the newest payloads");
        System.out.println("CompiledSectionSnapshotInboxSelfTest passed");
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
