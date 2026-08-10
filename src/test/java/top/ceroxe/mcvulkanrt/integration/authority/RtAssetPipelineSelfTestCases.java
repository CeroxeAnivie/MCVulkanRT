package top.ceroxe.mcvulkanrt.integration.authority;

import net.minecraft.core.SectionPos;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetResourceGeneration;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetTestResources;
import top.ceroxe.mcvulkanrt.integration.asset.RtAssetCompiler;

/** Direct G4-ready -> G5 capture -> G7 completion integration evidence. */
public final class RtAssetPipelineSelfTestCases {
    private RtAssetPipelineSelfTestCases() {
    }

    public static void runAll() {
        preferredReadyRemovalPreservesIndexedFifoOwnership();
        deferredQueueIsBoundedAndDeterministic();
        authorityBlockedLedgerIsBoundedAndEventWoken();
        blockedLedgerIsBoundedAndEventWoken();
        authorityDebtDoesNotStarveUnrelatedSections();
        neverPublishedEmptySectionBypassesSnapshotAndWorker();
        emptySectionBecomingNonEmptyLeavesAuthorityFastPath();
        publishedSectionBecomingEmptyStillEmitsRemoval();
        animatedGeometryCompilesOnceWithoutTimedRecapture();
        compilerCompletionBackpressureIsRetried();
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, false, false);
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, false, false)) {
            RtAssetCompilationPipeline pipeline = new RtAssetCompilationPipeline(
                    fixture.registry(), fixture.factory(), () -> resources
            );
            try {
                long deadline = System.nanoTime() + 10_000_000_000L;
                RtAssetCompilationPipelineSnapshot snapshot;
                do {
                    pipeline.tick();
                    snapshot = pipeline.snapshot();
                    if (snapshot.completions() != 0L && snapshot.readySectionDebt() == 0
                            && snapshot.compiler().pending() == 0
                            && snapshot.compiler().building() == 0
                            && snapshot.compiler().completed() == 0) break;
                    if (System.nanoTime() >= deadline) {
                        throw new AssertionError("G4-G7 runtime pipeline did not drain in ten seconds");
                    }
                    Thread.onSpinWait();
                } while (true);
                snapshot = pipeline.snapshot();
                check(snapshot.captureAttempts() > 0L && snapshot.captured() > 0L,
                        "ready Section never reached G5 capture");
                check(fixture.registry().contentSnapshot().assetResourceGeneration()
                                == resources.generation(),
                        "pre-level process-global resource generation was discarded");
                check(snapshot.submitted() > 0L && snapshot.completions() > 0L,
                        "captured Section never reached G7 completion");
                check(snapshot.resultsClosed() == snapshot.compiler().built()
                                + snapshot.compiler().empty(),
                        "G7 result ownership did not close at the pre-G8 boundary");
                check(snapshot.admissionTraceSequence() == snapshot.preflightAttempts()
                                && snapshot.admissionTraceOverwritten() == 0L,
                        "G4-G7 admission trace did not retain every host-test admission");
                RtAssetAdmissionTraceEntry trace = pipeline.admissionTraceEntry(0L);
                check(trace != null && trace.preflightAdmission()
                                == top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission.CAPTURE_REQUIRED
                                && trace.captureStatus()
                                == top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureStatus.CAPTURED
                                && trace.sectionKey() != RtReadySectionQueue.EMPTY
                                && trace.dependencyFingerprint() != 0L,
                        "pipeline trace lost capture identity or dependency evidence");
                check(snapshot.compiler().activeResultLeases() == 0
                                && snapshot.compiler().reservedResultBytes() == 0L,
                        "runtime pipeline retained result debt");
                check(!snapshot.gateFailed(), "valid runtime pipeline failed closed");
            } finally {
                pipeline.close();
            }
            RtAssetCompilationPipelineSnapshot closed = pipeline.snapshot();
            check(closed.closed() && closed.compiler().closed()
                            && closed.compiler().activeResultLeases() == 0
                            && closed.compiler().reservedResultBytes() == 0L,
                    "pipeline shutdown retained compiler ownership");
        }
    }

    private static void preferredReadyRemovalPreservesIndexedFifoOwnership() {
        RtReadySectionQueue queue = new RtReadySectionQueue(3);
        check(queue.offer(10L) && queue.offer(20L) && queue.offer(30L),
                "indexed ready FIFO rejected available capacity");
        check(queue.pollPreferred(20L) == 20L && queue.size() == 2,
                "preferred ready removal did not detach the exact key");
        check(queue.offer(20L), "preferred key could not be safely re-enqueued");
        check(queue.poll() == 10L && queue.poll() == 30L && queue.poll() == 20L,
                "preferred removal changed FIFO order or confused a re-enqueued key");
        check(queue.poll() == RtReadySectionQueue.EMPTY && queue.size() == 0,
                "indexed ready FIFO retained phantom ownership");
        check(queue.offer(40L) && queue.offer(50L) && queue.offer(60L)
                        && !queue.offer(70L) && queue.backpressure() == 1L,
                "indexed ready FIFO did not enforce its fixed capacity");
        queue.clear();
        check(queue.size() == 0 && queue.maximumSize() == 3,
                "indexed ready FIFO cleanup lost peak evidence or retained debt");
    }

    private static void compilerCompletionBackpressureIsRetried() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(4L, false, false);
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, false, false)) {
            RtAssetCompiler constrained = new RtAssetCompiler(
                    stamp -> true, 2, 1, 8, 1L, 1L
            );
            RtAssetCompilationPipeline pipeline = new RtAssetCompilationPipeline(
                    fixture.registry(), fixture.factory(), () -> resources, constrained
            );
            try {
                RtAssetCompilationPipelineSnapshot snapshot = pipeline.snapshot();
                long deadline = System.nanoTime() + 10_000_000_000L;
                while (snapshot.compilerCompletionBackpressure() == 0L) {
                    pipeline.tick();
                    snapshot = pipeline.snapshot();
                    if (System.nanoTime() >= deadline) {
                        throw new AssertionError("compiler result-byte backpressure was not observed");
                    }
                    Thread.onSpinWait();
                }
                check(snapshot.deferredOffers() > 0L
                                && snapshot.compiler().reservedResultBytes() == 0L
                                && snapshot.compiler().activeResultLeases() == 0
                                && !snapshot.gateFailed(),
                        "compiler completion backpressure lost retry ownership or leaked bytes");
            } finally {
                pipeline.close();
            }
            RtAssetCompilationPipelineSnapshot closed = pipeline.snapshot();
            check(closed.closed() && closed.deferredSectionDebt() == 0
                            && closed.compiler().pending() == 0
                            && closed.compiler().building() == 0
                            && closed.compiler().completed() == 0,
                    "compiler completion backpressure retained shutdown debt");
        }
    }

    private static void deferredQueueIsBoundedAndDeterministic() {
        RtDeferredSectionQueue queue = new RtDeferredSectionQueue(3);
        check(queue.defer(5L, 10L, 0), "first deferred admission was rejected");
        check(queue.defer(3L, 10L, 0), "second deferred admission was rejected");
        check(queue.defer(5L, 10L, 1) && queue.size() == 2 && queue.coalesced() == 1L,
                "same-key deferred admission did not coalesce");
        check(queue.pollDue(10L) == RtDeferredSectionQueue.EMPTY,
                "deferred Section became eligible before its due tick");
        check(queue.pollDue(11L) == 3L && queue.lastPolledDeferrals() == 1,
                "equal-deadline ordering or deferral provenance was nondeterministic");
        check(queue.cancel(5L) == 2 && queue.size() == 0,
                "revision promotion did not cancel the exact delayed key");
        check(!queue.contains(5L) && !queue.contains(3L),
                "deferred queue retained a removed key index");
        check(queue.defer(7L, 20L, 0) && queue.defer(8L, 20L, 0)
                        && queue.defer(9L, 20L, 0),
                "fixed queue rejected admitted capacity");
        check(!queue.defer(10L, 20L, 0) && queue.backpressure() == 1L,
                "fixed queue did not report capacity backpressure");
        queue.clear();
        check(queue.size() == 0 && queue.maximumSize() == 3,
                "deferred queue cleanup lost peak evidence or retained debt");
    }

    private static void blockedLedgerIsBoundedAndEventWoken() {
        RtBlockedSectionLedger ledger = new RtBlockedSectionLedger(2);
        check(ledger.block(3L, top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission.BLOCKED_AMBIENT_OCCLUSION,
                        1L, 1L, 1L, 0L, 0L),
                "first blocked Section was rejected");
        check(ledger.block(3L, top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission.BLOCKED_ANIMATION_CLOCK,
                        1L, 1L, 1L, 1L, 0L)
                        && ledger.size() == 1 && ledger.coalesced() == 1L,
                "same blocked key did not coalesce and replace its reason");
        check(ledger.block(5L, top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission.BLOCKED_FLUID_ASSETS,
                        1L, 1L, 1L, 1L, 0L),
                "second blocked Section was rejected");
        check(!ledger.block(7L, top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionCaptureAdmission.BLOCKED_FLUID_ASSETS,
                        1L, 1L, 1L, 1L, 0L)
                        && ledger.backpressure() == 1L,
                "blocked ledger did not expose capacity pressure");
        ledger.clear();
        check(ledger.size() == 0 && ledger.maximumSize() == 2,
                "blocked ledger cleanup lost peak evidence or retained debt");
    }

    private static void authorityBlockedLedgerIsBoundedAndEventWoken() {
        RtAuthorityBlockedSectionLedger ledger = new RtAuthorityBlockedSectionLedger(2);
        check(ledger.block(11L) && ledger.block(12L),
                "authority-blocked ledger rejected available capacity");
        check(ledger.suppress(11L) && ledger.contains(11L)
                        && ledger.suppressedWakeups() == 1L,
                "unchanged authority barrier was incorrectly removed by a repeated ready hint");
        check(ledger.block(11L) && ledger.size() == 2 && ledger.coalesced() == 1L,
                "authority-blocked ledger did not coalesce the same Section");
        check(ledger.contains(11L) && ledger.wake(11L) && !ledger.contains(11L)
                        && ledger.wakeups() == 1L,
                "fresh ready hint did not wake the exact authority-blocked Section");
        check(ledger.block(13L) && ledger.size() == 2,
                "woken authority slot was not reusable");
        check(!ledger.block(14L) && ledger.backpressure() == 1L,
                "authority-blocked ledger did not enforce fixed capacity");
        ledger.clear();
        check(ledger.size() == 0 && ledger.contains(12L) == false,
                "authority-blocked ledger retained debt after clear");

        RtAssetResourceGeneration resources = RtAssetTestResources.cube(8L, false, false);
        try (RtAssetCompilerTestFixture fixture =
                     new RtAssetCompilerTestFixture(resources, false, false)) {
            RtAuthorityBlockedSectionLedger productionLedger =
                    new RtAuthorityBlockedSectionLedger(1 << 19);
            long sectionKey = SectionPos.asLong(0, 0, 0);
            check(productionLedger.block(sectionKey),
                    "production-size authority ledger rejected its first key");
            long[] woken = new long[1];
            check(productionLedger.wakeUnblocked(
                            fixture.registry(), woken, 1, 1 << 10
                    ) == 1
                            && woken[0] == sectionKey
                            && productionLedger.size() == 0,
                    "production-size ledger placed fresh debt outside its bounded wake window");
        }
    }

    private static void animatedGeometryCompilesOnceWithoutTimedRecapture() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(2L, false, true);
        try (RtAssetCompilerTestFixture fixture =
                     new RtAssetCompilerTestFixture(resources, false, false)) {
            RtAssetCompilationPipeline pipeline = new RtAssetCompilationPipeline(
                    fixture.registry(), fixture.factory(), () -> resources
            );
            try {
                long deadline = System.nanoTime() + 10_000_000_000L;
                RtAssetCompilationPipelineSnapshot built = pipeline.snapshot();
                while (built.completions() == 0L || built.readySectionDebt() != 0
                        || built.compiler().pending() != 0 || built.compiler().building() != 0
                        || built.compiler().completed() != 0) {
                    pipeline.tick();
                    built = pipeline.snapshot();
                    if (System.nanoTime() >= deadline) {
                        throw new AssertionError("animated Section did not compile and drain");
                    }
                    Thread.onSpinWait();
                }
                check(built.preflightBlockedAnimationClock() == 0L
                                && built.blockedSectionDebt() == 0
                                && built.captureAttempts() > 0L
                                && built.captured() == built.captureAttempts()
                                && built.submitted() == built.captured()
                                && built.completions() == built.submitted()
                                && built.compiler().built() == built.completions(),
                        "animated geometry did not preserve the G4-G7 admission/build ledger");
                long captures = built.captureAttempts();
                long submissions = built.submitted();
                long completions = built.completions();
                for (int tick = 0; tick < 512; tick++) pipeline.tick();
                RtAssetCompilationPipelineSnapshot stable = pipeline.snapshot();
                check(stable.captureAttempts() == captures
                                && stable.submitted() == submissions
                                && stable.completions() == completions
                                && stable.blockedSectionDebt() == 0
                                && !stable.gateFailed(),
                        "animation time alone recaptured or rebuilt immutable Section geometry");
            } finally {
                pipeline.close();
            }
        }
    }

    private static void authorityDebtDoesNotStarveUnrelatedSections() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(3L, false, false);
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, false, false)) {
            RtAssetCompilationPipeline pipeline = new RtAssetCompilationPipeline(
                    fixture.registry(), fixture.factory(), () -> resources
            );
            try {
                fixture.queueOriginBlockChange();
                long rejectedStampsBefore = fixture.registry().contentSnapshot().rejectedStampCaptures();
                for (int tick = 0; tick < 64; tick++) pipeline.tick();
                RtAssetCompilationPipelineSnapshot waiting = pipeline.snapshot();
                check(waiting.preflightAttempts() > 0L
                                && waiting.preflightAwaitingAuthority() == 0L
                                && waiting.awaitingAuthorityDebt() == 0
                                && waiting.readySectionDebt() == 0
                                && waiting.deferredSectionDebt() == 0
                                && !waiting.gateFailed()
                                && fixture.registry().contentSnapshot().rejectedStampCaptures()
                                == rejectedStampsBefore,
                        "unrelated ready Sections were starved by ordered G4 debt: " + waiting);
                long attemptsBeforeDrain = waiting.preflightAttempts();
                for (int tick = 0; tick < 256; tick++) pipeline.tick();
                check(pipeline.snapshot().preflightAttempts() == attemptsBeforeDrain,
                        "ordered G4 debt entered a preflight hot-retry loop");

                fixture.flushAuthority();
                RtAssetCompilationPipelineSnapshot drained = pipeline.snapshot();
                for (int tick = 0; tick < 256
                        && (drained.readySectionDebt() != 0 || drained.completions() == 0L);
                     tick++) {
                    pipeline.tick();
                    drained = pipeline.snapshot();
                }
                check(drained.readySectionDebt() == 0
                                && drained.preflightAwaitingAuthority() == 0L
                                && drained.completions() > 0L
                                && !drained.gateFailed(),
                        "authority-drain wake did not resume the preserved ready hint");
            } finally {
                pipeline.close();
            }
        }
    }

    private static void neverPublishedEmptySectionBypassesSnapshotAndWorker() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(5L, false, false);
        try (RtAssetCompilerTestFixture fixture =
                     new RtAssetCompilerTestFixture(resources, false, false, false)) {
            RtAssetCompilationPipeline pipeline = new RtAssetCompilationPipeline(
                    fixture.registry(), fixture.factory(), () -> resources
            );
            try {
                for (int tick = 0; tick < 256 && pipeline.snapshot().readySectionDebt() != 0;
                     tick++) {
                    pipeline.tick();
                }
                RtAssetCompilationPipelineSnapshot snapshot = pipeline.snapshot();
                check(snapshot.preflightEmptySections() == 0L
                                && snapshot.preflightEmptyLocalNoOps() == 0L
                                && snapshot.preflightEmptyRemovalCaptures() == 0L,
                        "G4-filtered empty Section leaked into G7 preflight");
                check(fixture.registry().contentSnapshot().neverNonEmptyAdmissionsFiltered() > 0L,
                        "never-published empty Section was not filtered at its G4 source");
                check(snapshot.captureAttempts() == 0L && snapshot.captured() == 0L
                                && snapshot.compiler().started() == 0L
                                && snapshot.compiler().empty() == 0L
                                && snapshot.compiler().stableIdEntries() == 0
                                && fixture.sourcePreflightCalls() == 0L,
                        "empty no-op consumed a snapshot, worker slot, completion, or stable ID");
                check(!snapshot.gateFailed(), "empty no-op failed the G7 scope gate");
                RtAssetPipelineJfrSelfTestCases.assertRecorded(snapshot);
            } finally {
                pipeline.close();
            }
        }
    }

    private static void emptySectionBecomingNonEmptyLeavesAuthorityFastPath() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(7L, false, false);
        try (RtAssetCompilerTestFixture fixture =
                     new RtAssetCompilerTestFixture(resources, false, false, false)) {
            RtAssetCompilationPipeline pipeline = new RtAssetCompilationPipeline(
                    fixture.registry(), fixture.factory(), () -> resources
            );
            try {
                for (int tick = 0; tick < 256 && pipeline.snapshot().readySectionDebt() != 0;
                     tick++) pipeline.tick();
                RtAssetCompilationPipelineSnapshot empty = pipeline.snapshot();
                check(empty.readySectionDebt() == 0 && empty.preflightEmptyLocalNoOps() == 0L
                                && fixture.registry().contentSnapshot()
                                .neverNonEmptyAdmissionsFiltered() > 0L
                                && fixture.sourcePreflightCalls() == 0L,
                        "initial empty authority state did not stop at the G4 fast path");

                fixture.makeOriginSectionNonEmpty();
                long attemptsBeforeDrain = pipeline.snapshot().preflightAttempts();
                for (int tick = 0; tick < 64; tick++) pipeline.tick();
                check(pipeline.snapshot().preflightAttempts() == attemptsBeforeDrain,
                        "queued emptiness reconciliation allowed stale authority admission");

                fixture.changeBlockInsideSection(SectionPos.asLong(0, 0, 0));
                long deadline = System.nanoTime() + 10_000_000_000L;
                RtAssetCompilationPipelineSnapshot rebuilt = pipeline.snapshot();
                while (rebuilt.compiler().built() == 0L || rebuilt.readySectionDebt() != 0
                        || rebuilt.compiler().pending() != 0 || rebuilt.compiler().building() != 0
                        || rebuilt.compiler().completed() != 0) {
                    pipeline.tick();
                    rebuilt = pipeline.snapshot();
                    if (System.nanoTime() >= deadline) {
                        throw new AssertionError("empty-to-nonempty transition did not drain");
                    }
                    Thread.onSpinWait();
                }
                check(rebuilt.preflightCaptureRequired() > 0L
                                && fixture.sourcePreflightCalls() > 0L
                                && rebuilt.compiler().stableIdEntries() > 0
                                && !rebuilt.gateFailed(),
                        "empty-to-nonempty transition remained trapped in the authority fast path");
            } finally {
                pipeline.close();
            }
        }
    }

    private static void publishedSectionBecomingEmptyStillEmitsRemoval() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(6L, false, false);
        try (RtAssetCompilerTestFixture fixture =
                     new RtAssetCompilerTestFixture(resources, true, false, false)) {
            RtAssetCompilationPipeline pipeline = new RtAssetCompilationPipeline(
                    fixture.registry(), fixture.factory(), () -> resources
            );
            try {
                long deadline = System.nanoTime() + 10_000_000_000L;
                RtAssetCompilationPipelineSnapshot initial = pipeline.snapshot();
                while (initial.readySectionDebt() != 0
                        || initial.compiler().pending() != 0
                        || initial.compiler().building() != 0
                        || initial.compiler().completed() != 0) {
                    pipeline.tick();
                    initial = pipeline.snapshot();
                    if (System.nanoTime() >= deadline) {
                        throw new AssertionError("initial non-empty Section did not publish");
                    }
                    Thread.onSpinWait();
                }
                RtAssetCompilationPipelineSnapshot published = initial;
                check(published.compiler().built() > 0L
                                && published.compiler().stableIdEntries() > 0,
                        "published Section did not retain its exact removal identity");

                RtAssetAdmissionTraceEntry publishedTrace = pipeline.admissionTraceEntry(0L);
                check(publishedTrace != null
                                && publishedTrace.captureStatus()
                                == top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureStatus.CAPTURED,
                        "published build lost its exact Section trace");
                long sectionKey = publishedTrace.sectionKey();
                fixture.makeOriginSectionEmpty();
                long sourcePreflightsBeforeEmpty = fixture.sourcePreflightCalls();
                fixture.changeBlockInsideSection(sectionKey);
                deadline = System.nanoTime() + 10_000_000_000L;
                while (pipeline.snapshot().compiler().empty() == 0L) {
                    pipeline.tick();
                    if (System.nanoTime() >= deadline) {
                        throw new AssertionError("non-empty to empty transition did not complete: "
                                + pipeline.snapshot());
                    }
                    Thread.onSpinWait();
                }
                RtAssetCompilationPipelineSnapshot emptied = pipeline.snapshot();
                check(emptied.preflightEmptyRemovalCaptures() > 0L
                                && emptied.compiler().empty() > 0L
                                && emptied.compiler().stableIdEntries()
                                == published.compiler().stableIdEntries()
                                && fixture.sourcePreflightCalls() == sourcePreflightsBeforeEmpty,
                        "empty optimization swallowed a required mesh/instance removal identity");
                check(!emptied.gateFailed(), "empty removal transition failed the G7 gate");
            } finally {
                pipeline.close();
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
