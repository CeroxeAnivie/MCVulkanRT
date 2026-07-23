package top.ceroxe.mcvulkanrt.minecraft.terrain.snapshot;

import net.minecraft.SharedConstants;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.material.Fluids;
import top.ceroxe.mcvulkanrt.minecraft.diagnostics.McBridgeClock;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McSectionCompileRequest;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McCompileRequestBacklog;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncCause;
import top.ceroxe.mcvulkanrt.minecraft.terrain.McTerrainResyncOwner;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McSectionCompileDispatchStop;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McSectionCompileDispatcher;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McSectionCompileExecutor;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McSectionCompileFailure;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McSectionCompileFailureCoordinator;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McSectionCompileFailureKind;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McSectionCompileFailureMailbox;
import top.ceroxe.mcvulkanrt.minecraft.terrain.compile.McSectionCompileSubmission;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletion;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletionCoordinator;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileCompletionMailbox;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompileLane;
import top.ceroxe.mcvulkanrt.minecraft.world.McCompletionOffer;
import top.ceroxe.mcvulkanrt.minecraft.world.McDirtyReason;
import top.ceroxe.mcvulkanrt.minecraft.world.McSectionCompileTicket;
import top.ceroxe.mcvulkanrt.minecraft.world.McSectionRevision;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldVersion;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldLedger;
import top.ceroxe.mcvulkanrt.minecraft.world.McWorldPublicationLease;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionKey;
import top.ceroxe.mcvulkanrt.renderer.scene.SectionVoxelSnapshot;

import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Fixed parallelism, source ownership, failure transport, and resync escalation checks. */
public final class McSectionCompileExecutorSelfTest {
    private McSectionCompileExecutorSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        boundsInFlightOwnershipAndDrainsOnClose();
        transportsTypedFailureIntoExactResync();
        escalatesFailureTransportOverflowToFullResync();
        preservesBacklogOwnershipAcrossSaturationAndShutdown();
        accountsEveryDispatcherBacklogLoss();
        admitsRealWorkerCompletionIntoExactLedgerLease();
        rejectsNonOwnerSubmission();
        System.out.println("McSectionCompileExecutorSelfTest passed");
    }

    private static void boundsInFlightOwnershipAndDrainsOnClose() throws Exception {
        Thread owner = Thread.currentThread();
        McSectionCompileFailureMailbox failures = new McSectionCompileFailureMailbox(owner, 4);
        ArrayBlockingQueue<McCompileCompletion<McSectionSnapshotCompilation>> completions =
                new ArrayBlockingQueue<>(2);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        McSectionCompileExecutor executor = new McSectionCompileExecutor(
                owner,
                1,
                source -> {
                    entered.countDown();
                    await(release);
                    return compilation(source.key());
                },
                completion -> completions.offer(completion)
                        ? McCompletionOffer.ENQUEUED
                        : McCompletionOffer.RESYNC_REQUIRED,
                failures
        );
        McSectionCompileRequest<McSectionSnapshotSource> first = request(1);
        require(executor.trySubmit(first) == McSectionCompileSubmission.ACCEPTED,
                "first request must transfer into worker ownership");
        require(entered.await(5, TimeUnit.SECONDS), "worker did not start");
        require(executor.trySubmit(request(2)) == McSectionCompileSubmission.SATURATED,
                "parallelism must bound active plus queued ownership");
        release.countDown();
        McCompileCompletion<McSectionSnapshotCompilation> completion =
                completions.poll(5, TimeUnit.SECONDS);
        require(completion != null && completion.ticket() == first.ticket(),
                "success must preserve the exact compile ticket");
        awaitCondition(() -> executor.inFlightCount() == 0, "worker ownership did not release");
        executor.close();
        require(executor.trySubmit(request(3)) == McSectionCompileSubmission.SHUTDOWN,
                "closed executor must not consume caller-owned source");
    }

    private static void transportsTypedFailureIntoExactResync() throws Exception {
        Thread owner = Thread.currentThread();
        McSectionCompileFailureMailbox failures = new McSectionCompileFailureMailbox(owner, 4);
        McSectionCompileExecutor executor = new McSectionCompileExecutor(
                owner,
                1,
                source -> {
                    throw new IllegalStateException("intentional worker failure");
                },
                ignored -> McCompletionOffer.ENQUEUED,
                failures
        );
        McSectionCompileRequest<McSectionSnapshotSource> request = request(10);
        require(executor.trySubmit(request) == McSectionCompileSubmission.ACCEPTED,
                "failing request must still transfer into worker ownership");
        awaitCondition(() -> failures.size() == 1, "worker failure was not transported");
        McSectionCompileFailure failure = failures.poll();
        require(failure.kind() == McSectionCompileFailureKind.EXTRACTION_FAILED,
                "compiler exception must retain its terminal kind");
        require(failure.message().contains("intentional worker failure"),
                "bounded failure evidence must retain the root message");
        failures.offer(failure);

        McTerrainResyncOwner resync = new McTerrainResyncOwner(owner, 4);
        new McSectionCompileFailureCoordinator(failures, resync).drain(4);
        var batch = resync.drain();
        require(batch.sectionCauseMasks().get(request.ticket().sectionRevision().sectionKey())
                        == McTerrainResyncCause.WORKER_FAILURE.bit(),
                "worker failure must request exact Vanilla source recreation");
        executor.close();
    }

    private static void escalatesFailureTransportOverflowToFullResync() throws Exception {
        Thread owner = Thread.currentThread();
        McSectionCompileFailureMailbox failures = new McSectionCompileFailureMailbox(owner, 1);
        McSectionCompileExecutor executor = new McSectionCompileExecutor(
                owner,
                1,
                source -> compilation(source.key()),
                ignored -> McCompletionOffer.RESYNC_REQUIRED,
                failures
        );
        McSectionCompileRequest<McSectionSnapshotSource> request = request(20);
        executor.trySubmit(request);
        awaitCondition(() -> failures.size() == 1, "completion overflow signal was not retained");
        McSectionCompileFailure dropped = McSectionCompileFailure.extraction(
                request(21).ticket(), new IllegalStateException("second loss"), McBridgeClock.nowNanos()
        );
        require(!failures.offer(dropped), "full failure mailbox must report coordinate loss");

        McTerrainResyncOwner resync = new McTerrainResyncOwner(owner, 4);
        var report = new McSectionCompileFailureCoordinator(failures, resync).drain(4);
        require(report.overflow() != null && report.overflow().droppedFailures() == 1L,
                "failure overflow count must remain observable");
        var batch = resync.drain();
        require(batch.fullResync(), "lost failure coordinates must escalate to allChanged");
        require((batch.fullResyncCauseMask() & McTerrainResyncCause.WORKER_FAILURE.bit()) != 0
                        && (batch.fullResyncCauseMask()
                        & McTerrainResyncCause.COMPLETION_MAILBOX_OVERFLOW.bit()) != 0,
                "full recovery must aggregate queued and dropped root causes");
        executor.close();
    }

    private static void rejectsNonOwnerSubmission() throws Exception {
        Thread owner = Thread.currentThread();
        McSectionCompileFailureMailbox failures = new McSectionCompileFailureMailbox(owner, 1);
        McSectionCompileExecutor executor = new McSectionCompileExecutor(
                owner, 1, source -> compilation(source.key()), ignored -> McCompletionOffer.ENQUEUED, failures
        );
        ArrayBlockingQueue<Throwable> result = new ArrayBlockingQueue<>(1);
        Thread foreign = Thread.ofPlatform().start(() -> {
            try {
                executor.trySubmit(request(30));
                result.offer(new AssertionError("foreign submission unexpectedly succeeded"));
            } catch (Throwable expected) {
                result.offer(expected);
            }
        });
        foreign.join(5_000L);
        Throwable failure = result.poll(1, TimeUnit.SECONDS);
        require(failure instanceof IllegalStateException,
                "non-owner submission must fail before transferring source ownership");
        executor.close();
    }

    private static void preservesBacklogOwnershipAcrossSaturationAndShutdown() throws Exception {
        Thread owner = Thread.currentThread();
        McSectionCompileFailureMailbox failures = new McSectionCompileFailureMailbox(owner, 4);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        McSectionCompileExecutor executor = new McSectionCompileExecutor(
                owner,
                1,
                source -> {
                    entered.countDown();
                    await(release);
                    return compilation(source.key());
                },
                ignored -> McCompletionOffer.ENQUEUED,
                failures
        );
        McTerrainResyncOwner resync = new McTerrainResyncOwner(owner, 4);
        McSectionCompileDispatcher dispatcher = new McSectionCompileDispatcher(
                new McCompileRequestBacklog<>(owner, 4, 2), executor, resync
        );
        dispatcher.offer(request(40));
        dispatcher.offer(request(41));

        var firstPass = dispatcher.pump(4);
        require(firstPass.submitted() == 1
                        && firstPass.stop() == McSectionCompileDispatchStop.EXECUTOR_SATURATED,
                "saturated pump must stop without destructively polling the successor");
        require(firstPass.remainingBacklog() == 1 && entered.await(5, TimeUnit.SECONDS),
                "successor source must remain backlog-owned while the worker is full");
        release.countDown();
        awaitCondition(() -> executor.inFlightCount() == 0, "first dispatch did not complete");
        var secondPass = dispatcher.pump(4);
        require(secondPass.submitted() == 1
                        && secondPass.stop() == McSectionCompileDispatchStop.BACKLOG_DRAINED,
                "released capacity must transfer the retained successor exactly once");
        awaitCondition(() -> executor.inFlightCount() == 0, "second dispatch did not complete");

        dispatcher.offer(request(42));
        executor.close();
        var shutdownPass = dispatcher.pump(4);
        require(shutdownPass.submitted() == 0
                        && shutdownPass.stop() == McSectionCompileDispatchStop.EXECUTOR_SHUTDOWN
                        && shutdownPass.remainingBacklog() == 1,
                "shutdown must leave unsubmitted source under backlog ownership");
        require(resync.drain().sectionCauseMasks().isEmpty(),
                "capacity and shutdown are not source loss and must not invent resync work");
    }

    private static void admitsRealWorkerCompletionIntoExactLedgerLease() throws Exception {
        Thread owner = Thread.currentThread();
        SectionKey key = new SectionKey(50, 0, 0);
        McWorldLedger ledger = new McWorldLedger(owner);
        ledger.attachWorld();
        ledger.enterChunk(key.chunkKey(), java.util.Set.of(key));
        McSectionCompileTicket ticket = ledger.issueCompileTicket(
                key,
                McCompileLane.FULL_SECTION,
                McDirtyReason.VANILLA_RENDER_DIRTY.bit(),
                1L
        );
        McCompileCompletionMailbox<McSectionSnapshotCompilation> completionMailbox =
                new McCompileCompletionMailbox<>(owner, 2);
        McCompileCompletionCoordinator<McSectionSnapshotCompilation> completions =
                new McCompileCompletionCoordinator<>(ledger, completionMailbox, 2);
        McSectionCompileFailureMailbox failures = new McSectionCompileFailureMailbox(owner, 2);
        McSectionCompileExecutor executor = new McSectionCompileExecutor(
                owner,
                1,
                source -> compilation(source.key()),
                completions::offer,
                failures
        );

        require(executor.trySubmit(new McSectionCompileRequest<>(ticket, source(key), false))
                        == McSectionCompileSubmission.ACCEPTED,
                "ledger-issued request must transfer to the worker");
        awaitCondition(() -> completionMailbox.size() == 1, "worker completion did not reach coordinator");
        var report = completions.drain(2, 2L);
        require(report.acceptedCompletions() == 1 && failures.size() == 0,
                "current worker ticket must admit without recovery evidence");
        McWorldPublicationLease<McSectionSnapshotCompilation> lease = completions.beginPublication();
        require(lease != null
                        && lease.acceptedCompletions().get(ticket.requestSequence())
                        .payload().snapshot().key().equals(key),
                "publication lease must pair the exact accepted ticket with its compiled snapshot");
        completions.acknowledge(lease.leaseId());
        require(completions.admittedCompletionCount() == 0,
                "acknowledging publication must release the exact compiled payload");
        executor.close();
    }

    private static void accountsEveryDispatcherBacklogLoss() {
        Thread owner = Thread.currentThread();
        McSectionCompileExecutor executor = new McSectionCompileExecutor(
                owner,
                1,
                source -> compilation(source.key()),
                ignored -> McCompletionOffer.ENQUEUED,
                new McSectionCompileFailureMailbox(owner, 2)
        );
        McTerrainResyncOwner resync = new McTerrainResyncOwner(owner, 4);
        McSectionCompileDispatcher dispatcher = new McSectionCompileDispatcher(
                new McCompileRequestBacklog<>(owner, 1, 1), executor, resync
        );
        McSectionCompileRequest<McSectionSnapshotSource> retained = request(60);
        McSectionCompileRequest<McSectionSnapshotSource> rejected = request(61);
        McSectionCompileRequest<McSectionSnapshotSource> interactive = new McSectionCompileRequest<>(
                request(62).ticket(), source(new SectionKey(62, 0, 0)), true
        );
        dispatcher.offer(retained);
        dispatcher.offer(rejected);
        dispatcher.offer(interactive);

        var batch = resync.drain();
        require(batch.sectionCauseMasks().get(rejected.ticket().sectionRevision().sectionKey())
                        == McTerrainResyncCause.BACKLOG_REJECTION.bit(),
                "dispatcher must recover a request rejected by bounded backlog capacity");
        require(batch.sectionCauseMasks().get(retained.ticket().sectionRevision().sectionKey())
                        == McTerrainResyncCause.BACKLOG_EVICTION.bit(),
                "dispatcher must recover background source evicted by interactive work");
        require(dispatcher.backlogSize() == 1,
                "interactive replacement must remain backlog-owned after exact loss accounting");
        executor.close();
    }

    private static McSectionCompileRequest<McSectionSnapshotSource> request(int coordinate) {
        SectionKey key = new SectionKey(coordinate, 0, 0);
        McSectionCompileTicket ticket = new McSectionCompileTicket(
                coordinate + 1L,
                new McWorldVersion(1L, 1L),
                new McSectionRevision(1L, key, coordinate + 1L, 1L, 1L, 1L),
                McCompileLane.FULL_SECTION,
                McDirtyReason.VANILLA_RENDER_DIRTY.bit(),
                1L
        );
        return new McSectionCompileRequest<>(ticket, source(key), false);
    }

    private static McSectionSnapshotSource source(SectionKey key) {
        FluidModel missing = new FluidModel(
                ChunkSectionLayer.TRANSLUCENT, null, null, null, null
        );
        return McSectionSnapshotSource.forTesting(
                key,
                BlockAndTintGetter.EMPTY,
                new BlockColors(),
                new FluidStateModelSet(Map.of(Fluids.WATER, missing), missing),
                McSectionLightSnapshot.uniform(key, 15, 0)
        );
    }

    private static McSectionSnapshotCompilation compilation(SectionKey key) {
        return new McSectionSnapshotCompilation(
                new SectionVoxelSnapshot(
                        key,
                        new int[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                        new byte[SectionVoxelSnapshot.BLOCKS_PER_SECTION],
                        true,
                        false
                ),
                new McSectionSnapshotDiagnostics(0, 0, 0, 0, 0)
        );
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting for test release");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("worker interrupted", interrupted);
        }
    }

    private static void awaitCondition(BooleanSupplier condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        require(condition.getAsBoolean(), message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
