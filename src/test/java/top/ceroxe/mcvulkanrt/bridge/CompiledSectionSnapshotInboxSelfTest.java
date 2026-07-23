package top.ceroxe.mcvulkanrt.bridge;

import top.ceroxe.mcvulkanrt.renderer.orchestration.work.BoundedPriorityBlockingQueue;
import top.ceroxe.mcvulkanrt.renderer.orchestration.work.SectionWorkLane;
import top.ceroxe.mcvulkanrt.renderer.orchestration.work.SectionWorkTicket;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.PackedSectionMembership;
import top.ceroxe.mcvulkanrt.renderer.scene.SceneUpdateBatch;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;
import net.minecraft.client.renderer.block.BlockAndTintGetter;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Locks the worker-to-render-thread latest-generation transfer contract. */
public final class CompiledSectionSnapshotInboxSelfTest {
    private CompiledSectionSnapshotInboxSelfTest() {
    }

    public static void main(String[] args) {
        schedulesInteractiveSectionWorkWithoutConsumingUnboundedPayloads();
        reconcilesOnlyChangedPackedTargetPublications();
        resourceInvalidationRejectsLateWorkerCompletionAndPreservesMutationGeneration();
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
        CompiledSectionSnapshotInbox.DrainResult firstBoundedDrain =
                bounded.drain(Set.of(middle, newest), 1);
        require(firstBoundedDrain.accepted().size() == 1 && firstBoundedDrain.pendingAfter() == 1,
                "bounded handoff must retain accepted work beyond downstream capacity");
        require(bounded.drain(Set.of(middle, newest), 1).accepted().size() == 1,
                "the next downstream window must consume the retained compiled payload");
        expectFailure(() -> bounded.drain(Set.of(), -1));
        System.out.println("CompiledSectionSnapshotInboxSelfTest passed");
    }

    private static void schedulesInteractiveSectionWorkWithoutConsumingUnboundedPayloads() {
        BoundedPriorityBlockingQueue<SectionWorkTicket> queue =
                new BoundedPriorityBlockingQueue<>(3, SectionWorkTicket::compareTo);
        SectionWorkTicket background = new SectionWorkTicket(
                new SectionKey(1, 2, 3),
                1L,
                0L,
                SceneUpdateBatch.sourceFlagsForChunkStreaming(),
                SectionWorkLane.BACKGROUND
        );
        SectionWorkTicket foreground = new SectionWorkTicket(
                new SectionKey(2, 2, 3),
                2L,
                0L,
                SceneUpdateBatch.sourceFlagsForChunkStreaming(),
                SectionWorkLane.FOREGROUND
        );
        SectionWorkTicket interactive = new SectionWorkTicket(
                new SectionKey(3, 2, 3),
                3L,
                7L,
                SceneUpdateBatch.sourceFlagsForBlockMutation(),
                SectionWorkLane.INTERACTIVE
        );
        require(queue.offer(background) && queue.offer(foreground) && queue.offer(interactive),
                "bounded scheduler must admit work through its declared capacity");
        require(queue.remainingCapacity() == 0 && !queue.offer(new SectionWorkTicket(
                        new SectionKey(4, 2, 3),
                        4L,
                        0L,
                        SceneUpdateBatch.sourceFlagsForChunkStreaming(),
                        SectionWorkLane.STREAMING
                )), "bounded scheduler must reject payload ownership beyond its hard capacity");
        require(queue.poll() == interactive, "interactive work must preempt queued terrain streaming");
        require(queue.poll() == foreground, "foreground work must precede background maintenance");
        require(queue.removeIf(ticket -> ticket == background),
                "generation cancellation must remove the exact immutable ticket");
        require(queue.remainingCapacity() == 3,
                "every priority-queue removal path must return its capacity permit exactly once");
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

    private static void resourceInvalidationRejectsLateWorkerCompletionAndPreservesMutationGeneration() {
        SectionKey key = new SectionKey(12, 4, -7);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AsyncRtSectionSnapshotPipeline pipeline = new AsyncRtSectionSnapshotPipeline((region, position) -> {
            started.countDown();
            await(release, "resource-race fixture worker was never released");
            return snapshot(key, 19);
        });
        pipeline.reconcileTarget(PackedSectionMembership.canonicalDistinct(java.util.List.of(key)));
        AsyncRtSectionSnapshotPipeline.SourceAdmission admission = pipeline.submitExistingRegion(
                key,
                BlockAndTintGetter.EMPTY,
                SceneUpdateBatch.sourceFlagsForBlockMutation(),
                73L
        );
        require(admission.accepted(), "precondition: mutation source must enter the worker lane");
        await(started, "resource-race fixture worker did not start");

        AsyncRtSectionSnapshotPipeline.ResourceInvalidation invalidation =
                pipeline.invalidateResourceGeneration();
        require(invalidation.preservedMutationGenerations() == 1 && invalidation.recoveryTickets() == 1,
                "resource invalidation must convert the consumed mutation into one recovery fact");
        AsyncRtSectionSnapshotPipeline.FailedSourceBatch recovery =
                pipeline.snapshotFailuresForTarget(Set.of());
        AsyncRtSectionSnapshotPipeline.FailedSource failure = recovery.failures().get(key);
        require(failure != null && failure.mutationGeneration() == 73L
                        && failure.version() != admission.version(),
                "recovery must preserve producer generation while replacing the stale worker generation");

        release.countDown();
        awaitCondition(() -> pipeline.supersededWorkerCompletions() > 0L,
                "the old worker did not reach the stale-completion gate");
        require(pipeline.drainForSourceFlags(SceneUpdateBatch.SOURCE_BLOCK_MUTATION).snapshots().isEmpty(),
                "an old worker completion crossed the resource-generation boundary");
        AsyncRtSectionSnapshotPipeline.FailedSourceBatch afterLateCompletion =
                pipeline.snapshotFailuresForTarget(Set.of());
        require(afterLateCompletion.failures().get(key).equals(failure),
                "late old-generation completion must not overwrite the synthetic recovery fact");
    }

    private static void await(CountDownLatch latch, String message) {
        try {
            if (!latch.await(5L, TimeUnit.SECONDS)) throw new AssertionError(message);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(message, interrupted);
        }
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition, String message) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.onSpinWait();
        }
        throw new AssertionError(message);
    }

    private static SectionVoxelSnapshot snapshot(SectionKey key, int voxelTypeId) {
        int[] ids = new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION];
        ids[0] = voxelTypeId;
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
