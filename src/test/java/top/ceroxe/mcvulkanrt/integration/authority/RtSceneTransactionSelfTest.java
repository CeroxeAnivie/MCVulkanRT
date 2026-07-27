package top.ceroxe.mcvulkanrt.integration.authority;

import com.sun.management.ThreadMXBean;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResult;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetBuildResultTestFactory;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompiler;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompilerTestFactory;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetTestResources;
import top.ceroxe.mcvulkanrt.integration.asset.RtSectionAssetIds;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureCode;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleFailureDetail;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleSnapshot;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtLifecycleState;
import top.ceroxe.mcvulkanrt.integration.lifecycle.RtProviderStatus;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneApplyGateway;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneGateSnapshot;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneLatencyHistogramSelfTestCases;
import top.ceroxe.mcvulkanrt.integration.scene.RtScenePipelineJfrSelfTestCases;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTakeoverState;
import top.ceroxe.mcvulkanrt.integration.scene.RtSceneTransactionAssembler;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHud;
import top.ceroxe.mcvulkanrt.integration.scene.RtTakeoverHudSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtResourceSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTaskStamp;
import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import net.minecraft.server.Bootstrap;
import net.minecraft.SharedConstants;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

/** G8 atomicity, fault, reset/removal, ownership, allocation and throughput gate. */
public final class RtSceneTransactionSelfTest {
    private static final int BATCH_RESULTS = 4_096;
    private static final int SMALL_RESULTS = 8_192;
    private static final int EMPTY_TRANSACTIONS = 2_000;

    private RtSceneTransactionSelfTest() {
    }

    public static void main(String[] arguments) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        long started = System.nanoTime();
        RtSceneLatencyHistogramSelfTestCases.runAll();
        takeoverHudReusesImmutableStateSnapshots();
        frameOwnerSuppressesSceneHudWrites();
        acceptanceIsTheOnlyCommitPoint();
        applyTimingSeparatesProviderExecutionFromOwnerObservation();
        admissionBackpressureReusesPreparedTransaction();
        providerBackpressureRetainsTheExactTransaction();
        mismatchAndFailureNeverAdvanceAcceptedState();
        staleResultAndCloseReleaseEveryLease();
        identitylessEmptyResultsDoNotFragmentSceneBatches();
        latestSectionResultCoalescesBeforeDrain();
        resetAndRetirementAreAtomic();
        pipelineUnloadClosesG3ToG8Retirement();
        pipelineCloseReturnsInFlightSceneLeasesBeforeCompilerAudit();
        g7SubmitBackpressureCannotStarveG8Maintenance();
        PerformanceSample batch = batchedPerformance();
        PerformanceSample small = smallPerformance();
        EmptySample empty = emptyPerformance();
        // Keep adversarial synchronous exceptions after the steady-state benchmark. Deliberately
        // deoptimizing this exact hot call site first would measure exception recovery state, not
        // the normal-path throughput that the performance threshold is defined to protect.
        synchronousGatewayFailuresReleaseEveryLease();
        System.out.printf(
                "G8_SELF_TEST_PASS batchResults=%d batchResultsPerSecond=%d batchAllocatedBytesPerResult=%d batchAssemblyP95Nanos=%d batchAssemblyMaxNanos=%d smallResults=%d smallResultsPerSecond=%d smallAllocatedBytesPerResult=%d emptyTransactions=%d emptyTransactionsPerSecond=%d elapsedNanos=%d%n",
                batch.operations(), batch.operationsPerSecond(), batch.allocatedBytesPerOperation(),
                batch.p95Nanos(), batch.maximumNanos(), small.operations(),
                small.operationsPerSecond(), small.allocatedBytesPerOperation(),
                empty.transactions(), empty.transactionsPerSecond(), System.nanoTime() - started
        );
    }

    private static void takeoverHudReusesImmutableStateSnapshots() {
        for (RtSceneTakeoverState state : RtSceneTakeoverState.values()) {
            RtTakeoverHud.publishScene(state);
            RtTakeoverHudSnapshot first = RtTakeoverHud.current();
            RtTakeoverHud.publishScene(state);
            check(RtTakeoverHud.current() == first,
                    "unchanged takeover state allocated a new HUD snapshot: " + state);
            check(first.stateLine().getString().equals("RT: " + switch (state) {
                        case HOST_ONLY -> "HOST ONLY";
                        case SCENE_ACCEPTED -> "SCENE ACCEPTED";
                        case FRAME_SCHEDULED -> "FRAME SCHEDULED";
                        case RT_PRESENTING -> "RT PRESENTING";
                        case BLOCKED -> "BLOCKED";
                        case FAILED -> "FAILED";
                    })
                            && first.fpsLine().getString().equals("RT FPS: N/A"),
                    "HUD state or pre-G9 FPS claim diverged from the takeover ledger: " + state);
        }
        RtTakeoverHud.publishScene(RtSceneTakeoverState.HOST_ONLY);
    }

    private static void frameOwnerSuppressesSceneHudWrites() {
        RtTakeoverHud.activateFrameOwner();
        try {
            RtTakeoverHud.publishFrame(RtSceneTakeoverState.FRAME_SCHEDULED);
            RtTakeoverHudSnapshot frameState = RtTakeoverHud.current();
            RtTakeoverHud.publishScene(RtSceneTakeoverState.SCENE_ACCEPTED);
            check(RtTakeoverHud.current() == frameState,
                    "G8 overwrote the active G9 HUD owner and reintroduced state flicker");
        } finally {
            RtTakeoverHud.deactivateFrameOwner();
        }
        RtTakeoverHud.publishScene(RtSceneTakeoverState.HOST_ONLY);
    }

    private static void acceptanceIsTheOnlyCommitPoint() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, false, false);
        try (RtAssetCompiler owner = new RtAssetCompiler(stamp -> true)) {
            ControlledGateway gateway = new ControlledGateway();
            RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(gateway, stamp -> true);
            try {
                RtAssetBuildResult result = built(owner, resources, 1L);
                check(scene.offer(result), "valid G7 result was not admitted");
                scene.tick(false);
                RtSceneGateSnapshot submitted = scene.snapshot();
                check(submitted.acceptedSceneRevision() == -1L && submitted.inFlight()
                                && gateway.lastTransaction().revision() == 0L,
                        "apply admission was confused with acceptance");
                check(gateway.lastTransaction().upserts().textures().size() == 1
                                && gateway.lastTransaction().upserts().materials().size() == 1
                                && gateway.lastTransaction().upserts().meshes().size() == 1
                                && gateway.lastTransaction().upserts().instances().size() == 1,
                        "dependency-ordered transaction omitted a required asset");
                gateway.lastTicket().acceptExact();
                scene.tick(false);
                RtSceneGateSnapshot accepted = scene.snapshot();
                check(accepted.acceptedSceneRevision() == 0L
                                && accepted.takeoverState() == RtSceneTakeoverState.SCENE_ACCEPTED
                                && accepted.openResultLeases() == 0 && !accepted.gateFailed(),
                        "exact apply acceptance did not commit and release the batch");
                RtScenePipelineJfrSelfTestCases.assertRecorded(accepted);
            } finally {
                scene.close();
            }
            assertCompilerClean(owner, "acceptance commit");
        }
    }

    private static void applyTimingSeparatesProviderExecutionFromOwnerObservation() {
        ControlledGateway gateway = new ControlledGateway();
        RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(gateway, stamp -> true);
        try {
            scene.requestReset();
            scene.tick(false);
            gateway.lastTicket().acceptExactWithTiming(1_000L, 2_000L);
            LockSupport.parkNanos(20_000_000L);
            scene.tick(false);
            RtSceneGateSnapshot snapshot = scene.snapshot();
            check(snapshot.timedApplyCompletions() == 1L
                            && snapshot.untimedApplyCompletions() == 0L,
                    "production command timing was not distinguished from test fallback timing");
            check(snapshot.applyMaximumNanos() == 2_000L
                            && snapshot.applyQueueMaximumNanos() == 1_000L,
                    "Provider execution or queue timing was polluted by owner observation delay");
            check(snapshot.applyObservationMaximumNanos() >= 10_000_000L
                            && snapshot.applyWallMaximumNanos() >= 10_000_000L,
                    "end-to-end observation delay was hidden instead of retained separately");
        } finally {
            scene.close();
        }
    }

    private static void admissionBackpressureReusesPreparedTransaction() {
        ControlledGateway gateway = new ControlledGateway();
        gateway.rejectNext = RtLifecycleFailureCode.COMMAND_QUEUE_FULL;
        RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(gateway, stamp -> true);
        try {
            scene.requestReset();
            scene.tick(false);
            SceneTransaction first = gateway.lastAttempt();
            check(scene.snapshot().prepared() && scene.snapshot().transactionsBuilt() == 1L,
                    "queue-full rejection lost the prepared transaction");
            scene.tick(false);
            check(gateway.lastTransaction() == first && scene.snapshot().transactionsBuilt() == 1L
                            && scene.snapshot().admissionBackpressure() == 1L,
                    "queue-full retry rebuilt or renumbered an immutable transaction");
            gateway.lastTicket().acceptExact();
            scene.tick(false);
            check(scene.snapshot().acceptedSceneRevision() == 0L && !scene.snapshot().gateFailed(),
                    "retried prepared transaction did not converge");
        } finally {
            scene.close();
        }
    }

    private static void mismatchAndFailureNeverAdvanceAcceptedState() {
        ControlledGateway mismatchGateway = new ControlledGateway();
        RtSceneTransactionAssembler mismatch =
                new RtSceneTransactionAssembler(mismatchGateway, stamp -> true);
        try {
            mismatch.requestReset();
            mismatch.tick(false);
            mismatchGateway.lastTicket().acceptRevision(9L);
            mismatch.tick(false);
            check(mismatch.snapshot().acceptedSceneRevision() == -1L
                            && mismatch.snapshot().gateFailed()
                            && mismatch.snapshot().lastFailureCode()
                            == RtLifecycleFailureCode.PROVIDER_CONTRACT_VIOLATION,
                    "mismatched apply result advanced host acceptance");
        } finally {
            mismatch.close();
        }

        ControlledGateway failureGateway = new ControlledGateway();
        RtSceneTransactionAssembler failure =
                new RtSceneTransactionAssembler(failureGateway, stamp -> true);
        try {
            failure.requestReset();
            failure.tick(false);
            failureGateway.lastTicket().fail(
                    RtLifecycleFailureCode.COMMAND_FAILED,
                    new IllegalStateException("injected-apply-failure")
            );
            failure.tick(false);
            check(failure.snapshot().acceptedSceneRevision() == -1L
                            && failure.snapshot().applyFailures() == 1L
                            && failure.snapshot().gateFailed(),
                    "apply exception advanced host acceptance or escaped diagnostics");
        } finally {
            failure.close();
        }
    }

    private static void providerBackpressureRetainsTheExactTransaction() {
        ControlledGateway gateway = new ControlledGateway();
        RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(gateway, stamp -> true);
        try {
            scene.requestReset();
            scene.tick(false);
            SceneTransaction original = gateway.lastTransaction();
            gateway.lastTicket().fail(
                    RtLifecycleFailureCode.PROVIDER_BACKPRESSURE,
                    new IllegalStateException("injected-provider-backpressure")
            );
            scene.tick(false);
            RtSceneGateSnapshot deferred = scene.snapshot();
            check(gateway.lastTransaction() == original
                            && gateway.attempts.size() == 1
                            && scene.snapshot().transactionsBuilt() == 1L
                            && deferred.retryDeferredTicks() > 0L
                            && deferred.currentRetryBackoffNanos() == 1_000_000L
                            && deferred.maximumRetryBackoffNanos() == 1_000_000L
                            && scene.snapshot().acceptedSceneRevision() == -1L
                            && !scene.snapshot().gateFailed(),
                    "Provider backpressure rebuilt, hot-retried, committed, or failed the batch");
            long retryDeadline = System.nanoTime() + 1_000_000_000L;
            while (gateway.attempts.size() == 1) {
                scene.tick(false);
                if (System.nanoTime() >= retryDeadline) {
                    throw new AssertionError("Provider retry backoff did not expire");
                }
                Thread.onSpinWait();
            }
            check(gateway.lastTransaction() == original && gateway.attempts.size() == 2,
                    "Provider retry changed the immutable transaction identity");
            gateway.lastTicket().acceptExact();
            scene.tick(false);
            check(scene.snapshot().acceptedSceneRevision() == original.revision()
                            && scene.snapshot().currentRetryBackoffNanos() == 0L
                            && scene.snapshot().openResultLeases() == 0,
                    "Provider backpressure retry did not converge without debt");
        } finally {
            scene.close();
        }
    }

    private static void synchronousGatewayFailuresReleaseEveryLease() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(9L, false, false);
        try (RtAssetCompiler owner = new RtAssetCompiler(stamp -> true)) {
            RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(
                    new ThrowingGateway(true, false), stamp -> true
            );
            check(scene.offer(built(owner, resources, 91L)),
                    "synchronous apply failure test result was not admitted");
            scene.tick(false);
            check(scene.snapshot().gateFailed() && scene.snapshot().applyFailures() == 1L
                            && scene.snapshot().openResultLeases() == 0,
                    "synchronous gateway apply failure escaped fail-closed lease cleanup");
            scene.close();
            assertCompilerClean(owner, "synchronous apply failure");
        }

        try (RtAssetCompiler owner = new RtAssetCompiler(stamp -> true)) {
            RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(
                    new ThrowingGateway(false, true), stamp -> true
            );
            check(scene.offer(built(owner, resources, 92L)),
                    "ticket polling failure test result was not admitted");
            scene.tick(false);
            scene.tick(false);
            check(scene.snapshot().gateFailed() && scene.snapshot().applyFailures() == 1L
                            && scene.snapshot().openResultLeases() == 0,
                    "ticket polling failure escaped fail-closed lease cleanup");
            scene.close();
            assertCompilerClean(owner, "ticket polling failure");
        }
    }

    private static void staleResultAndCloseReleaseEveryLease() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(2L, false, false);
        try (RtAssetCompiler owner = new RtAssetCompiler(stamp -> true)) {
            AtomicBoolean current = new AtomicBoolean(false);
            ControlledGateway gateway = new ControlledGateway();
            RtSceneTransactionAssembler scene =
                    new RtSceneTransactionAssembler(gateway, stamp -> current.get());
            check(scene.offer(built(owner, resources, 2L)), "stale test result was not queued");
            scene.tick(false);
            check(scene.snapshot().staleResults() == 1L && gateway.attempts.isEmpty()
                            && scene.snapshot().openResultLeases() == 0,
                    "stale result reached apply or retained its lease");
            scene.close();
            assertCompilerClean(owner, "stale discard");
        }

        try (RtAssetCompiler owner = new RtAssetCompiler(stamp -> true)) {
            ControlledGateway gateway = new ControlledGateway();
            RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(gateway, stamp -> true);
            check(scene.offer(built(owner, resources, 3L)), "close test result was not queued");
            scene.tick(false);
            check(scene.snapshot().inFlight(), "close test did not establish in-flight ownership");
            scene.close();
            check(scene.snapshot().openResultLeases() == 0 && scene.snapshot().closed(),
                    "close retained an in-flight result lease");
            assertCompilerClean(owner, "in-flight close");
        }
    }

    private static void identitylessEmptyResultsDoNotFragmentSceneBatches() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(8L, false, false);
        try (RtAssetCompiler owner = new RtAssetCompiler(stamp -> true)) {
            ControlledGateway gateway = new ControlledGateway();
            RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(
                    gateway, stamp -> true, 8, 8, 2
            );
            try {
                check(scene.offer(RtAssetBuildResultTestFactory.empty(
                                owner, stamp(resources, 1L, 1L), resources, null)),
                        "first identityless EMPTY result was not admitted");
                check(scene.offer(built(owner, resources, 2L)),
                        "first scene-changing result was not admitted");
                check(scene.offer(RtAssetBuildResultTestFactory.empty(
                                owner, stamp(resources, 3L, 3L), resources, null)),
                        "second identityless EMPTY result was not admitted");
                check(scene.offer(built(owner, resources, 4L)),
                        "second scene-changing result was not admitted");

                scene.tick(false);
                check(gateway.lastTransaction().upserts().meshes().size() == 2
                                && scene.snapshot().pendingResults() == 0
                                && scene.snapshot().openResultLeases() == 2,
                        "identityless EMPTY results fragmented the bounded scene-change batch");
                gateway.lastTicket().acceptExact();
                scene.tick(false);
                check(scene.snapshot().transactionsAccepted() == 1L
                                && scene.snapshot().resultsAccepted() == 4L
                                && scene.snapshot().resultsReleased() == 4L
                                && scene.snapshot().openResultLeases() == 0,
                        "mixed no-op/change batch did not conserve result ownership");
            } finally {
                scene.close();
            }
            assertCompilerClean(owner, "identityless EMPTY batching");
        }
    }

    private static void latestSectionResultCoalescesBeforeDrain() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(11L, false, false);
        try (RtAssetCompiler owner = new RtAssetCompiler(stamp -> true)) {
            ControlledGateway gateway = new ControlledGateway();
            gateway.autoComplete = true;
            RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(
                    gateway, stamp -> true, 8, 8, 1
            );
            RtAssetBuildResult older = RtAssetBuildResultTestFactory.built(
                    owner, stamp(resources, 55L, 1L), resources, ids(55L)
            );
            RtAssetBuildResult newer = RtAssetBuildResultTestFactory.built(
                    owner, stamp(resources, 55L, 2L), resources, ids(55L)
            );
            check(scene.offer(older) && scene.offer(newer) && !older.isOpen() && newer.isOpen(),
                    "latest-key coalescing did not immediately retire the superseded lease");
            scene.tick(false);
            scene.tick(false);
            RtSceneGateSnapshot snapshot = scene.snapshot();
            check(snapshot.transactionsAccepted() == 1L && snapshot.staleResults() == 1L
                            && snapshot.resultsAccepted() == 1L
                            && snapshot.resultsReleased() == 2L
                            && snapshot.openResultLeases() == 0 && !snapshot.gateFailed(),
                    "latest-key coalescing lost causality or lease accounting: " + snapshot);
            scene.close();
            assertCompilerClean(owner, "latest-key coalescing");
        }
    }

    private static void resetAndRetirementAreAtomic() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(3L, false, false);
        try (RtAssetCompiler owner = new RtAssetCompiler(stamp -> true)) {
            ControlledGateway gateway = new ControlledGateway();
            RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(gateway, stamp -> true);
            try {
                RtSectionAssetIds ids = ids(7L);
                check(scene.offer(RtAssetBuildResultTestFactory.built(
                        owner, stamp(resources, 7L, 7L), resources, ids)),
                        "retirement setup result was rejected");
                scene.tick(false);
                gateway.lastTicket().acceptExact();
                scene.tick(false);

                check(scene.offerRetirement(7L, 1L, 7L, ids),
                        "exact retirement was not admitted");
                scene.tick(false);
                SceneTransaction removal = gateway.lastTransaction();
                check(!removal.reset() && removal.removals().instanceIds().remaining() == 1
                                && removal.removals().meshIds().remaining() == 1
                                && removal.removals().instanceIds().get(0) == ids.instanceId()
                                && removal.removals().meshIds().get(0) == ids.meshId(),
                        "retirement transaction did not encode reverse-dependency identities");
                check(!scene.retirementAccepted(7L, 1L, 7L),
                        "retirement advanced before apply acceptance");
                gateway.lastTicket().acceptExact();
                scene.tick(false);
                check(scene.retirementAccepted(7L, 1L, 7L)
                                && scene.consumeAcceptedRetirement(7L, 1L, 7L),
                        "accepted retirement did not close its G3 handshake");

                scene.requestReset();
                scene.tick(false);
                ControlledTicket firstReset = gateway.lastTicket();
                scene.requestReset();
                firstReset.acceptExact();
                scene.tick(false);
                check(scene.snapshot().resetPending() && gateway.lastTransaction().reset()
                                && gateway.lastTransaction().revision() > removal.revision(),
                        "newer reset was cleared by an older in-flight acceptance");
                gateway.lastTicket().acceptExact();
                scene.tick(false);
                check(!scene.snapshot().resetPending() && scene.snapshot().resetsAccepted() == 2L,
                        "serialized reset sequence did not converge");
            } finally {
                scene.close();
            }
            assertCompilerClean(owner, "reset and retirement");
        }
    }

    private static void pipelineUnloadClosesG3ToG8Retirement() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(5L, false, false);
        try (RtAssetCompilerTestFixture fixture =
                     new RtAssetCompilerTestFixture(resources, false, false)) {
            ControlledGateway gateway = new ControlledGateway();
            gateway.autoComplete = true;
            RtAssetCompilationPipeline pipeline = new RtAssetCompilationPipeline(
                    fixture.registry(), fixture.factory(), () -> resources, null, gateway
            );
            try {
                RtAssetCompilationPipelineSnapshot built = pipeline.snapshot();
                long deadline = System.nanoTime() + 10_000_000_000L;
                while (built.scene().transactionsAccepted() < 2L
                        || built.compiler().stableIdEntries() == 0
                        || built.scene().openResultLeases() != 0) {
                    pipeline.tick();
                    built = pipeline.snapshot();
                    if (System.nanoTime() >= deadline) {
                        throw new AssertionError("G4-G8 pipeline did not publish initial scene: " + built);
                    }
                }
                int stableIds = built.compiler().stableIdEntries();
                fixture.unloadOriginChunk();

                boolean observedHeldRetirement = false;
                RtAssetCompilationPipelineSnapshot retired = pipeline.snapshot();
                while (fixture.registry().snapshot().retiringRecords() != 0
                        || retired.scene().pendingRetirements() != 0
                        || retired.scene().inFlight()) {
                    fixture.registry().confirmPendingRetirements(Integer.MAX_VALUE);
                    if (fixture.registry().snapshot().retiringRecords() != 0
                            && retired.scene().transactionsAccepted()
                            == built.scene().transactionsAccepted()) {
                        observedHeldRetirement = true;
                    }
                    pipeline.tick();
                    fixture.registry().reclaimAcknowledgedRetirements(Integer.MAX_VALUE);
                    retired = pipeline.snapshot();
                    if (System.nanoTime() >= deadline) {
                        throw new AssertionError("G3-G8 retirement did not converge: " + retired);
                    }
                }
                check(observedHeldRetirement && retired.scene().removedMeshes() > 0L
                                && retired.scene().removedInstances() > 0L,
                        "Section retirement was not held through an explicit G8 removal: held="
                                + observedHeldRetirement + ", before=" + built + ", after=" + retired
                                + ", registry=" + fixture.registry().snapshot());
                check(retired.compiler().stableIdEntries() < stableIds
                                && retired.scene().openResultLeases() == 0
                                && !retired.gateFailed(),
                        "accepted unload retained stable IDs, result debt, or gate failure");
            } finally {
                pipeline.close();
            }
            RtAssetCompilationPipelineSnapshot closed = pipeline.snapshot();
            check(closed.closed() && closed.scene().closed()
                            && closed.compiler().activeResultLeases() == 0
                            && closed.compiler().reservedResultBytes() == 0L,
                    "G0-G8 pipeline close retained scene/compiler debt");
        }
    }

    private static void pipelineCloseReturnsInFlightSceneLeasesBeforeCompilerAudit() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(10L, false, false);
        try (RtAssetCompilerTestFixture fixture =
                     new RtAssetCompilerTestFixture(resources, false, false)) {
            ControlledGateway gateway = new ControlledGateway();
            gateway.autoComplete = true;
            RtAssetCompilationPipeline pipeline = new RtAssetCompilationPipeline(
                    fixture.registry(), fixture.factory(), () -> resources, null, gateway
            );
            long deadline = System.nanoTime() + 10_000_000_000L;
            RtAssetCompilationPipelineSnapshot snapshot = pipeline.snapshot();
            while (snapshot.scene().transactionsAccepted() < 2L
                    || snapshot.compiler().stableIdEntries() == 0
                    || snapshot.scene().openResultLeases() != 0) {
                pipeline.tick();
                snapshot = pipeline.snapshot();
                if (System.nanoTime() >= deadline) {
                    throw new AssertionError("close-order setup did not converge: " + snapshot);
                }
            }

            gateway.autoComplete = false;
            fixture.changeBlockInsideSection(net.minecraft.core.SectionPos.asLong(0, 0, 0));
            deadline = System.nanoTime() + 10_000_000_000L;
            while (!snapshot.scene().inFlight() || snapshot.scene().openResultLeases() == 0) {
                pipeline.tick();
                snapshot = pipeline.snapshot();
                if (System.nanoTime() >= deadline) {
                    throw new AssertionError(
                            "close-order setup did not retain an in-flight result: " + snapshot
                    );
                }
            }

            pipeline.close();
            RtAssetCompilationPipelineSnapshot closed = pipeline.snapshot();
            check(closed.closed() && closed.scene().closed()
                            && closed.scene().openResultLeases() == 0
                            && closed.compiler().activeResultLeases() == 0
                            && closed.compiler().reservedResultBytes() == 0L
                            && !closed.compiler().gateFailed() && !closed.gateFailed(),
                    "pipeline shutdown audited G7 before returning its G8-owned result lease: "
                            + closed);
        }
    }

    private static void g7SubmitBackpressureCannotStarveG8Maintenance() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(6L, false, false);
        try (RtAssetCompilerTestFixture fixture =
                     new RtAssetCompilerTestFixture(resources, false, false)) {
            RtAssetCompilerTestFactory.BlockedCompiler blocked =
                    RtAssetCompilerTestFactory.blockedWorker(stamp -> true);
            ControlledGateway gateway = new ControlledGateway();
            gateway.autoComplete = true;
            RtAssetCompilationPipeline pipeline = new RtAssetCompilationPipeline(
                    fixture.registry(), fixture.factory(), () -> resources,
                    blocked.compiler(), gateway
            );
            try {
                long pressureDeadline = System.nanoTime() + 10_000_000_000L;
                RtAssetCompilationPipelineSnapshot beforePressure = pipeline.snapshot();
                RtAssetCompilationPipelineSnapshot pressured;
                do {
                    beforePressure = pipeline.snapshot();
                    pipeline.tick();
                    pressured = pipeline.snapshot();
                    if (System.nanoTime() >= pressureDeadline) {
                        throw new AssertionError("G7 submit backpressure was not reached");
                    }
                } while (pressured.submissionBackpressure()
                        == beforePressure.submissionBackpressure());
                check(pressured.scene().transactionsAdmitted()
                                > beforePressure.scene().transactionsAdmitted()
                                || pressured.scene().transactionsAccepted()
                                > beforePressure.scene().transactionsAccepted(),
                        "G7 submit backpressure skipped same-tick downstream G8 maintenance");
                blocked.release().countDown();
                long deadline = System.nanoTime() + 10_000_000_000L;
                RtAssetCompilationPipelineSnapshot drained = pressured;
                while (drained.compiler().pending() != 0 || drained.compiler().building() != 0
                        || drained.compiler().completed() != 0
                        || drained.scene().openResultLeases() != 0) {
                    pipeline.tick();
                    drained = pipeline.snapshot();
                    if (System.nanoTime() >= deadline) {
                        throw new AssertionError("G7-G8 pressure cycle did not drain: " + drained);
                    }
                }
                check(!drained.gateFailed(), "drained G7-G8 pressure cycle failed its gate");
            } finally {
                blocked.release().countDown();
                pipeline.close();
            }
        }
    }

    private static PerformanceSample batchedPerformance() {
        // The scored gate is a steady-state throughput contract. Warm the exact batch shape in a
        // separate owner first so tiered compilation is not charged to one configuration while a
        // different configuration happens to inherit compiled code.
        performance(1_024, 256, 0L, Long.MAX_VALUE);
        return performance(BATCH_RESULTS, 256, 100_000L, 4_096L);
    }

    private static PerformanceSample smallPerformance() {
        // One-result transactions exercise a different branch and allocation shape from batches.
        // Warm through the tiered-compilation threshold before the sole scored 8,192-result run.
        performance(8_192, 1, 0L, Long.MAX_VALUE);
        return performance(SMALL_RESULTS, 1, 20_000L, 8_192L);
    }

    private static PerformanceSample performance(
            int resultCount,
            int batchSize,
            long minimumResultsPerSecond,
            long maximumAllocatedBytesPerResult
    ) {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(4L, false, false);
        try (RtAssetCompiler owner = new RtAssetCompiler(stamp -> true)) {
            RtAssetBuildResult[] results = new RtAssetBuildResult[resultCount];
            for (int index = 0; index < resultCount; index++) {
                long ordinal = index + 100L;
                results[index] = RtAssetBuildResultTestFactory.built(
                        owner, stamp(resources, ordinal, ordinal), resources, ids(ordinal)
                );
            }
            ControlledGateway gateway = new ControlledGateway();
            gateway.autoComplete = true;
            RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(
                    gateway, stamp -> true, resultCount, resultCount, batchSize
            );
            ThreadMXBean allocationBean = allocationBean();
            long threadId = Thread.currentThread().threadId();
            long allocatedBefore = allocationBean == null ? 0L
                    : allocationBean.getThreadAllocatedBytes(threadId);
            long started = System.nanoTime();
            for (RtAssetBuildResult result : results) {
                check(scene.offer(result), "performance result queue rejected admitted capacity");
            }
            while (scene.acceptedTransactionCount() * batchSize < resultCount
                    || scene.openResultLeaseCount() != 0) {
                scene.tick(false);
            }
            long elapsed = System.nanoTime() - started;
            long allocated = allocationBean == null ? 0L
                    : allocationBean.getThreadAllocatedBytes(threadId) - allocatedBefore;
            RtSceneGateSnapshot snapshot = scene.snapshot();
            long resultsPerSecond = Math.multiplyExact((long) resultCount, 1_000_000_000L) / elapsed;
            long bytesPerResult = allocated / resultCount;
            check(resultsPerSecond >= minimumResultsPerSecond,
                    "G8 transaction throughput below gate: " + resultsPerSecond
                            + ", elapsed=" + elapsed + ", snapshot=" + snapshot);
            check(allocationBean == null || bytesPerResult <= maximumAllocatedBytesPerResult,
                    "G8 transaction allocation above gate: " + bytesPerResult);
            check(snapshot.assemblyP95Nanos() <= 5_000_000L
                            && snapshot.assemblyMaximumNanos() <= 50_000_000L
                            && snapshot.openResultLeases() == 0 && !snapshot.gateFailed(),
                    "G8 transaction latency/debt gate failed: " + snapshot);
            scene.close();
            assertCompilerClean(owner, "performance");
            return new PerformanceSample(
                    resultCount, elapsed, resultsPerSecond, bytesPerResult,
                    snapshot.assemblyP95Nanos(), snapshot.assemblyMaximumNanos()
            );
        }
    }

    private static EmptySample emptyPerformance() {
        ControlledGateway gateway = new ControlledGateway();
        gateway.autoComplete = true;
        RtSceneTransactionAssembler scene = new RtSceneTransactionAssembler(gateway, stamp -> true);
        long started = System.nanoTime();
        for (int index = 0; index < EMPTY_TRANSACTIONS; index++) {
            scene.requestReset();
            scene.tick(false);
            scene.tick(false);
        }
        long elapsed = System.nanoTime() - started;
        long transactionsPerSecond = EMPTY_TRANSACTIONS * 1_000_000_000L / elapsed;
        check(transactionsPerSecond >= 20_000L && !scene.snapshot().gateFailed()
                        && scene.snapshot().transactionsAccepted() == EMPTY_TRANSACTIONS,
                "empty transaction throughput/debt gate failed: " + transactionsPerSecond);
        scene.close();
        return new EmptySample(EMPTY_TRANSACTIONS, elapsed, transactionsPerSecond);
    }

    private static RtAssetBuildResult built(
            RtAssetCompiler owner,
            RtAssetResourceGeneration resources,
            long ordinal
    ) {
        return RtAssetBuildResultTestFactory.built(
                owner, stamp(resources, ordinal, ordinal), resources, ids(ordinal)
        );
    }

    private static RtSectionAssetIds ids(long ordinal) {
        return new RtSectionAssetIds(
                3L << 58 | ordinal,
                4L << 58 | ordinal,
                1L
        );
    }

    private static RtSnapshotTaskStamp stamp(
            RtAssetResourceGeneration resources,
            long sectionKey,
            long recordGeneration
    ) {
        long[] keys = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] generations = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] geometry = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] shading = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] light = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        long[] biome = new long[RtDependencyStamp.NEIGHBOR_COUNT];
        RtDependencyStamp dependency = new RtDependencyStamp(
                1L, 0L, 0L, resources.generation(), 0L, sectionKey,
                keys, generations, geometry, shading, light, biome, sectionKey + 1L
        );
        return new RtSnapshotTaskStamp(
                sectionKey + 1L, RtAuthorityRecordKind.SECTION, sectionKey,
                1L, recordGeneration, 1L, recordGeneration,
                new RtResourceSnapshot(0L, 0L, 0L, 0L, resources), dependency
        );
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!(bean instanceof ThreadMXBean allocation) || !allocation.isThreadAllocatedMemorySupported()) {
            return null;
        }
        if (!allocation.isThreadAllocatedMemoryEnabled()) allocation.setThreadAllocatedMemoryEnabled(true);
        return allocation;
    }

    private static void assertCompilerClean(RtAssetCompiler owner, String phase) {
        check(owner.snapshot().activeResultLeases() == 0
                        && owner.snapshot().reservedResultBytes() == 0L,
                phase + " retained G7 result ownership");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record PerformanceSample(
            long operations,
            long elapsedNanos,
            long operationsPerSecond,
            long allocatedBytesPerOperation,
            long p95Nanos,
            long maximumNanos
    ) {
    }

    private record EmptySample(long transactions, long elapsedNanos, long transactionsPerSecond) {
    }

    private static final class ControlledGateway implements RtSceneApplyGateway {
        private final List<SceneTransaction> attempts = new ArrayList<>();
        private final List<ControlledTicket> accepted = new ArrayList<>();
        private RtLifecycleFailureCode rejectNext = RtLifecycleFailureCode.NONE;
        private boolean autoComplete;

        @Override
        public ApplyTicket apply(SceneTransaction transaction) {
            attempts.add(transaction);
            if (rejectNext != RtLifecycleFailureCode.NONE) {
                RtLifecycleFailureCode rejection = rejectNext;
                rejectNext = RtLifecycleFailureCode.NONE;
                return ApplyTicket.rejected(rejection);
            }
            ControlledTicket ticket = new ControlledTicket(transaction.revision());
            accepted.add(ticket);
            if (autoComplete) ticket.acceptExact();
            return ticket;
        }

        @Override
        public RtLifecycleSnapshot lifecycleSnapshot() {
            return new RtLifecycleSnapshot(
                    1L, RtLifecycleState.READY, RtProviderStatus.READY,
                    new RtLifecycleFailureDetail(RtLifecycleFailureCode.NONE, "", ""),
                    0, 1 << 10, 0, 0L, 0L, 0L, 0L, 0L, 0L,
                    0, false, false, true, true, false, 0L
            );
        }

        SceneTransaction lastAttempt() {
            return attempts.getLast();
        }

        SceneTransaction lastTransaction() {
            return attempts.getLast();
        }

        ControlledTicket lastTicket() {
            return accepted.getLast();
        }
    }

    private static final class ControlledTicket implements RtSceneApplyGateway.ApplyTicket {
        private final long transactionRevision;
        private boolean done;
        private RayTracingRenderer.SceneUpdateResult result;
        private Throwable failure;
        private RtLifecycleFailureCode failureCode = RtLifecycleFailureCode.NONE;
        private boolean timingAvailable;
        private long queueNanos;
        private long executionNanos;
        private long completedNanos;

        private ControlledTicket(long transactionRevision) {
            this.transactionRevision = transactionRevision;
        }

        void acceptExact() {
            acceptRevision(transactionRevision);
        }

        void acceptExactWithTiming(long queueNanos, long executionNanos) {
            this.queueNanos = queueNanos;
            this.executionNanos = executionNanos;
            completedNanos = System.nanoTime();
            timingAvailable = true;
            acceptExact();
        }

        void acceptRevision(long revision) {
            result = new RayTracingRenderer.SceneUpdateResult(revision);
            done = true;
        }

        void fail(RtLifecycleFailureCode failureCode, Throwable failure) {
            this.failureCode = failureCode;
            this.failure = failure;
            done = true;
        }

        @Override
        public boolean accepted() {
            return true;
        }

        @Override
        public RtLifecycleFailureCode rejection() {
            return RtLifecycleFailureCode.NONE;
        }

        @Override
        public boolean isDone() {
            return done;
        }

        @Override
        public RayTracingRenderer.SceneUpdateResult resultNow() {
            return result;
        }

        @Override
        public Throwable failureNow() {
            return failure;
        }

        @Override
        public RtLifecycleFailureCode completionFailureCode() {
            return failureCode;
        }

        @Override
        public boolean commandTimingAvailable() {
            return timingAvailable;
        }

        @Override
        public long commandQueueNanos() {
            return queueNanos;
        }

        @Override
        public long commandExecutionNanos() {
            return executionNanos;
        }

        @Override
        public long commandCompletedNanos() {
            return completedNanos;
        }
    }

    private static final class ThrowingGateway implements RtSceneApplyGateway {
        private final boolean throwOnApply;
        private final boolean throwOnPoll;

        private ThrowingGateway(boolean throwOnApply, boolean throwOnPoll) {
            this.throwOnApply = throwOnApply;
            this.throwOnPoll = throwOnPoll;
        }

        @Override
        public ApplyTicket apply(SceneTransaction transaction) {
            if (throwOnApply) throw new IllegalStateException("injected-synchronous-apply-failure");
            return new ApplyTicket() {
                @Override
                public boolean accepted() {
                    return true;
                }

                @Override
                public RtLifecycleFailureCode rejection() {
                    return RtLifecycleFailureCode.NONE;
                }

                @Override
                public boolean isDone() {
                    if (throwOnPoll) throw new IllegalStateException("injected-ticket-poll-failure");
                    return false;
                }

                @Override
                public RayTracingRenderer.SceneUpdateResult resultNow() {
                    return null;
                }

                @Override
                public Throwable failureNow() {
                    return null;
                }

                @Override
                public RtLifecycleFailureCode completionFailureCode() {
                    return RtLifecycleFailureCode.NONE;
                }
            };
        }

        @Override
        public RtLifecycleSnapshot lifecycleSnapshot() {
            return new ControlledGateway().lifecycleSnapshot();
        }
    }
}
