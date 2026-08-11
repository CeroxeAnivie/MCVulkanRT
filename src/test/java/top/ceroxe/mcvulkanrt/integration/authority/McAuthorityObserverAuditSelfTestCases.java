package top.ceroxe.mcvulkanrt.integration.authority;

import java.util.concurrent.atomic.AtomicInteger;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;

final class McAuthorityObserverAuditSelfTestCases {
    private McAuthorityObserverAuditSelfTestCases() {
    }

    static void runAll() throws InterruptedException {
        cleanDrainProducesCompleteSnapshot();
        registryOnlyTopologyExcludesReplacementOwner();
        contentDependencyTopologyExcludesG5PlusOwners();
        snapshotTopologyExcludesG6PlusOwners();
        captureFirstDynamicTopologyOwnsNoLegacySceneWriter();
        activeDrainLatencyTracksP95AndTwoLargestSamples();
        tickDrainBudgetRetainsAndThenClearsDebt();
        frameDrainBudgetRetainsAndThenClearsDebt();
        overflowPermanentlyFailsGate();
        wrongThreadsPermanentlyFailGate();
        externalFailurePermanentlyFailsGate();
    }

    private static void frameDrainBudgetRetainsAndThenClearsDebt() {
        McAuthorityObserverHub hub = new McAuthorityObserverHub(1 << 10);
        int events = McAuthorityObserverHub.MAX_DRAIN_PER_FRAME + 17;
        for (int index = 0; index < events; index++) {
            check(hub.observe(
                    McAuthorityEventType.SECTION_LIGHT_DIRTY, 0, index, 0L,
                    0L, 0L, 0L, 0L, 0L, 0L
            ), "frame-budget setup rejected event");
        }
        check(hub.maintainAtRenderFrame() == McAuthorityObserverHub.MAX_DRAIN_PER_FRAME
                        && hub.snapshot().queueDepth() == 17L,
                "frame maintenance exceeded its fixed work boundary or lost debt");
        check(hub.maintainAtRenderFrame() == 17 && hub.snapshot().queueDepth() == 0L
                        && !hub.snapshot().gateFailed(),
                "frame maintenance did not converge retained event ownership");
    }

    private static void tickDrainBudgetRetainsAndThenClearsDebt() {
        McAuthorityObserverHub hub = new McAuthorityObserverHub(1 << 13);
        int events = McAuthorityObserverHub.MAX_DRAIN_PER_TICK + 904;
        for (int i = 0; i < events; i++) {
            check(hub.observe(
                    McAuthorityEventType.SECTION_LIGHT_DIRTY, 0, i, 0L,
                    0L, 0L, 0L, 0L, 0L, 0L
            ), "tick-budget setup rejected event");
        }

        check(hub.drainAvailableBounded() == McAuthorityObserverHub.MAX_DRAIN_PER_TICK,
                "tick drain exceeded or missed its budget");
        McAuthorityObserverSnapshot draining = hub.snapshot();
        check(draining.queueDepth() == 904L, "bounded tick drain lost debt accounting");
        check(McAuthorityObserverReporter.verdict(draining).equals("DRAINING"),
                "bounded debt was reported as a terminal failure");
        check(hub.drainAvailableBounded() == 904, "second tick did not clear retained debt");
        McAuthorityObserverSnapshot snapshot = hub.snapshot();
        check(snapshot.queueDepth() == 0L, "tick-budget test left queue debt");
        check(McAuthorityObserverReporter.verdict(snapshot).equals("PASS"),
                "cleared debt did not restore the pass verdict");
        check(snapshot.maximumObservedDepth() == events, "tick-budget peak depth mismatch");
        check(snapshot.maximumDrainBatch() == McAuthorityObserverHub.MAX_DRAIN_PER_TICK,
                "tick-budget maximum batch mismatch");
    }

    private static void cleanDrainProducesCompleteSnapshot() {
        McAuthorityObserverHub hub = new McAuthorityObserverHub(64);
        check(!hub.downstreamOwnersInstalled(), "G2-only hub installed a G3+ owner");
        check(hub.registrySnapshot() == null
                        && hub.snapshotFactorySnapshot() == null
                        && hub.assetPipelineSnapshot() == null
                        && hub.replacementReadinessSnapshot() == null,
                "G2-only hub exposed registry, snapshot, asset, or replacement state");
        for (int i = 0; i < 32; i++) {
            check(hub.observe(
                    McAuthorityEventType.CHUNK_ADD_HINT, 0, i, 0L,
                    0L, 0L, 0L, 0L, 0L, 0L
            ), "clean hub rejected event");
        }
        check(hub.drain(32) == 32, "clean hub drain mismatch");
        McAuthorityObserverSnapshot snapshot = hub.snapshot();
        check(!snapshot.gateFailed(), "clean audit failed");
        check(snapshot.logicalEventBytes() == 96 && snapshot.storedEventBytes() == 88,
                "snapshot event sizing");
        check(snapshot.reservedPrimitiveBytes() == 6_144L, "snapshot reserved primitive bytes");
        check(snapshot.acceptedEvents() == 32L && snapshot.consumedEvents() == 32L, "clean counts");
        check(snapshot.queueDepth() == 0L, "clean audit debt");
        check(snapshot.drainPasses() == 1L, "drain pass count");
        check(snapshot.maximumObservedDepth() == 32L, "peak queue depth");
        check(snapshot.maximumDrainBatch() == 32L, "maximum drain batch");
        check(snapshot.timedDrainPasses() == 1L
                        && snapshot.p95DrainNanos() > 0L
                        && snapshot.maximumDrainNanos() >= 0L,
                "active drain latency evidence is incomplete");
        check(snapshot.firstSequence() == 0L && snapshot.nextExpectedSequence() == 32L, "sequence range");
        check(snapshot.observedTypeMask() == 1L, "observed type mask");
        check(snapshot.countsByType()[McAuthorityEventType.CHUNK_ADD_HINT.id()] == 32L, "type count");
    }

    private static void registryOnlyTopologyExcludesReplacementOwner() {
        McAuthorityObserverHub hub = McAuthorityObserverHub.registryOnly(64);
        check(hub.registrySnapshot() != null,
                "registry-only topology did not install its declared authority owner");
        check(hub.snapshotFactorySnapshot() == null
                        && hub.assetPipelineSnapshot() == null
                        && hub.replacementReadinessSnapshot() == null
                        && hub.frameEnvironmentSnapshot() == null
                        && hub.actorStateSnapshot() == null
                        && hub.transientStateSnapshot() == null
                        && !hub.downstreamOwnersInstalled(),
                "registry-only topology leaked snapshot, asset, or replacement ownership");
    }

    private static void contentDependencyTopologyExcludesG5PlusOwners() {
        McAuthorityObserverHub hub = McAuthorityObserverHub.contentDependencyOnly(64);
        check(hub.registrySnapshot() != null && hub.contentSnapshot() != null
                        && hub.contentDependencyInstalled(),
                "G4-only topology did not install its declared content owner");
        check(hub.snapshotFactorySnapshot() == null
                        && hub.assetPipelineSnapshot() == null
                        && hub.replacementReadinessSnapshot() == null
                        && hub.frameEnvironmentSnapshot() == null
                        && hub.actorStateSnapshot() == null
                        && hub.transientStateSnapshot() == null
                        && !hub.downstreamOwnersInstalled(),
                "G4-only topology leaked a G5+ owner");
    }

    private static void snapshotTopologyExcludesG6PlusOwners() {
        McAuthorityObserverHub hub = McAuthorityObserverHub.snapshotOnly(64, new RtSnapshotTestSource());
        check(hub.registrySnapshot() != null && hub.contentSnapshot() != null
                        && hub.snapshotFactorySnapshot() != null
                        && hub.snapshotCaptureAuditSnapshot() != null
                        && hub.snapshotFactoryInstalled() && hub.snapshotCaptureAuditInstalled(),
                "G5-only topology did not install its declared snapshot owners");
        check(hub.assetPipelineSnapshot() == null
                        && hub.replacementReadinessSnapshot() == null
                        && hub.frameEnvironmentSnapshot() == null
                        && hub.actorStateSnapshot() == null
                        && hub.transientStateSnapshot() == null
                        && !hub.downstreamOwnersInstalled(),
                "G5-only topology leaked a G6+ owner");
        hub.drainAndResetForShutdown();
        check(hub.snapshotFactorySnapshot().closed()
                        && hub.snapshotFactorySnapshot().activeLeases() == 0,
                "G5-only topology did not close its fixed snapshot owner");
    }

    private static void captureFirstDynamicTopologyOwnsNoLegacySceneWriter() {
        McAuthorityObserverHub hub = McAuthorityObserverHub.captureFirstDynamic(
                64, new RtSnapshotTestSource()
        );
        check(hub.snapshotFactorySnapshot() != null
                        && hub.snapshotCaptureAuditSnapshot() != null
                        && hub.frameEnvironmentSnapshot() != null
                        && hub.actorStateSnapshot() != null
                        && hub.transientStateSnapshot() != null,
                "capture-first G6 did not install its bounded dynamic owners");
        check(hub.assetPipelineSnapshot() == null
                        && hub.replacementReadinessSnapshot() == null
                        && !hub.downstreamOwnersInstalled(),
                "capture-first G6 installed the legacy scene writer or replacement owner");

        check(hub.observeLevelChanged(1, 1L),
                "capture-first G6 active level transition was not queued");
        check(hub.drain(64) == 1,
                "capture-first G6 active level transition was not drained");
        long levelEpoch = hub.registrySnapshot().levelEpoch();
        check(hub.beginActorFrame(),
                "capture-first G6 actor frame did not open");
        check(hub.bindActorFrameResourceGeneration(1L),
                "capture-first G6 actor resource generation was rejected");
        check(hub.beginTransientFrame(),
                "capture-first G6 transient frame did not open");
        hub.beginTransientFramePayload(0.0D, 180.0D, 0.0D);
        check(hub.bindTransientFrameResourceGeneration(1L),
                "capture-first G6 transient resource generation was rejected");
        check(hub.bindDynamicFrameEnvironment(
                        1L, levelEpoch, 0.0D, 180.0D, 0.0D),
                "capture-first G6 did not bind one environment to both dynamic owners");
        hub.endActorFrame();
        hub.endTransientFrame();
        check(hub.actorStateSnapshot().framesPublished() == 1L
                        && hub.actorStateSnapshot().modelFrameEnvironmentRevision() == 1L
                        && hub.transientStateSnapshot().framesPublished() == 1L
                        && hub.transientStateSnapshot().environmentRevision() == 1L,
                "capture-first G6 lost the single dynamic environment binding before publish");
        hub.drainAndResetForShutdown();
    }

    private static void activeDrainLatencyTracksP95AndTwoLargestSamples() {
        McAuthorityObserverAudit audit = new McAuthorityObserverAudit();
        McAuthorityEventQueue queue = new McAuthorityEventQueue(64);
        for (int sample = 0; sample < 95; sample++) {
            audit.recordDrain(1L, 1L, 250_000L);
        }
        for (int sample = 0; sample < 3; sample++) {
            audit.recordDrain(1L, 1L, 250_001L);
        }
        audit.recordDrain(1L, 1L, 2_000_000L);
        audit.recordDrain(1L, 1L, 3_000_000L);
        audit.recordDrain(0L, 0L, 50_000_000L);

        McAuthorityObserverSnapshot snapshot = audit.snapshot(queue);
        check(snapshot.drainPasses() == 101L && snapshot.timedDrainPasses() == 100L,
                "empty drain was not separated from active latency samples");
        check(snapshot.p95DrainNanos() == 250_000L,
                "active drain nearest-rank P95 is incorrect");
        check(snapshot.maximumDrainNanos() == 3_000_000L
                        && snapshot.secondMaximumDrainNanos() == 2_000_000L,
                "active drain maximum or second maximum is incorrect");
    }

    private static void overflowPermanentlyFailsGate() {
        McAuthorityObserverHub hub = new McAuthorityObserverHub(64);
        for (int i = 0; i < 64; i++) {
            check(hub.observe(
                    McAuthorityEventType.PARTICLE_FACTORY_CREATED, 0, i, 0L,
                    0L, 0L, 0L, 0L, 0L, 0L
            ), "overflow setup failed");
        }
        check(!hub.observe(
                McAuthorityEventType.PARTICLE_FACTORY_CREATED, 0, 64L, 0L,
                0L, 0L, 0L, 0L, 0L, 0L
        ), "overflow event was accepted");
        check(hub.drain(64) == 64, "overflow drain mismatch");
        McAuthorityObserverSnapshot snapshot = hub.snapshot();
        check(snapshot.gateFailed() && snapshot.overflowEvents() == 1L, "overflow did not fail gate");
        check(McAuthorityObserverReporter.verdict(snapshot).equals("FAIL"),
                "overflow did not produce the terminal failure verdict");
        check(snapshot.queueDepth() == 0L, "overflow recovery left debt");
        check(snapshot.maximumObservedDepth() == 64L, "overflow peak depth was not retained");
    }

    private static void wrongThreadsPermanentlyFailGate() throws InterruptedException {
        McAuthorityObserverHub hub = new McAuthorityObserverHub(64);
        check(hub.observe(
                McAuthorityEventType.LEVEL_CHANGED, 0, 0L, 0L,
                0L, 0L, 0L, 0L, 0L, 0L
        ), "thread setup offer failed");
        AtomicInteger drained = new AtomicInteger();
        Thread consumer = Thread.ofPlatform().start(() -> drained.set(hub.drain(64)));
        consumer.join();
        check(drained.get() == 1, "first consumer did not drain");
        check(hub.drain(64) == 0, "second consumer acquired audit ownership");
        McAuthorityObserverSnapshot snapshot = hub.snapshot();
        check(snapshot.gateFailed(), "thread violations did not fail gate");
        check(snapshot.producerThreadViolations() == 1L, "producer thread violation missing");
        check(snapshot.consumerThreadViolations() == 1L, "consumer thread violation missing");
    }

    private static void externalFailurePermanentlyFailsGate() {
        McAuthorityObserverHub hub = new McAuthorityObserverHub(64);
        hub.markExternalFailure();
        check(hub.snapshot().gateFailed(), "external failure did not fail gate");
    }
}
