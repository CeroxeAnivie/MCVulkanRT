package top.ceroxe.mcvulkanrt.integration.authority;

import com.sun.management.ThreadMXBean;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import top.ceroxe.mcvulkanrt.integration.snapshot.MinecraftSnapshotSourceColorSelfTest;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtBlockEntitySnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtBlockEntitySnapshotData;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtEntitySnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtEntitySnapshotData;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureResult;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotCaptureStatus;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotAuthority;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactory;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFactorySnapshot;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotFailureStage;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotSourceException;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSnapshotTraceEntry;

import java.lang.management.ManagementFactory;
import java.util.concurrent.atomic.AtomicReference;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;
import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.expectThrows;

/** G5 immutability, provenance, fault, bounded-memory and cumulative G4→G5 performance gate. */
public final class RtSnapshotFactorySelfTest {
    private RtSnapshotFactorySelfTest() {
    }

    public static void main(String[] args) throws InterruptedException {
        long started = System.nanoTime();
        immutableSectionSurvivesSourceMutation();
        MinecraftSnapshotSourceColorSelfTest.verifyArgbToRgbBoundary();
        maximumAndEmptySectionsAreDeterministic();
        staleDependencyAfterCopyIsRejected();
        incompleteDuplicateAndExceptionalSourcesReleaseLeases();
        postCopyAuthorityFailureReleasesLease();
        poolBackpressureAndLeaseAbaAreClosed();
        actorSnapshotsValidateIdentityAndPrimitiveShape();
        isolatedLiveCaptureAuditClosesEveryLease();
        fatalErrorsPropagateAfterOwnedLeaseCleanup();
        wrongThreadIsTerminalAndTraceable();
        traceOverwriteAndShutdownAreExact();
        PerformanceSample performance = performanceAndAllocationGate();
        System.out.printf(
                "G5_HOST_PASS captures=%d elapsedNanos=%d capturesPerSecond=%d "
                        + "allocatedBytes=%d allocatedBytesPerCapture=%d p95Nanos=%d "
                        + "maxNanos=%d secondMaxNanos=%d poolBytes=%d totalNanos=%d%n",
                performance.captures(), performance.elapsedNanos(), performance.capturesPerSecond(),
                performance.allocatedBytes(), performance.allocatedBytesPerCapture(),
                performance.p95Nanos(), performance.maximumNanos(), performance.secondMaximumNanos(),
                performance.poolBytes(), System.nanoTime() - started
        );
    }

    private static void immutableSectionSurvivesSourceMutation() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        long sectionKey = SectionPos.asLong(0, 0, 0);
        RtSnapshotTestSource source = new RtSnapshotTestSource();
        RtSnapshotFactory factory = new RtSnapshotFactory(fixture.registry, source, () -> 7L, 2, 64);
        RtSnapshotCaptureResult<RtSectionSnapshot> result = factory.captureSection(sectionKey);
        check(result.status() == RtSnapshotCaptureStatus.CAPTURED, "ready Section was not captured");
        RtSectionSnapshot snapshot = result.snapshot();
        int state = snapshot.blockStateId(4, 5, 6);
        int light = snapshot.packedLight(-1, 0, 16);
        long seed = snapshot.modelSeed(3, 2, 1);
        long firstBe = snapshot.blockEntityPosition(0);
        check(snapshot.stamp().resources().originEpoch() == 7L, "origin epoch was not captured");
        check(snapshot.stamp().dependencyStamp().fingerprint() != 0L, "missing dependency evidence");
        check(snapshot.blockEntityCount() == 2, "Section BE membership was not copied");

        source.revision = 99;
        fixture.blockChanged(new BlockPos(4, 5, 6));
        fixture.flush();
        check(snapshot.blockStateId(4, 5, 6) == state, "snapshot retained mutable block source");
        check(snapshot.packedLight(-1, 0, 16) == light, "snapshot retained mutable light source");
        check(snapshot.modelSeed(3, 2, 1) == seed, "snapshot model seed changed after capture");
        check(snapshot.blockEntityPosition(0) == firstBe, "snapshot BE list changed after capture");
        check(snapshot.blockEntityPosition(0) < snapshot.blockEntityPosition(1),
                "BE positions were not canonicalized");

        AtomicReference<Throwable> workerFailure = new AtomicReference<>();
        Thread worker = Thread.ofPlatform().start(() -> {
            try {
                check(snapshot.blockStateId(4, 5, 6) == state, "worker observed torn Section value");
                check(snapshot.modelSeed(3, 2, 1) == seed, "worker observed torn seed");
            } catch (Throwable failure) {
                workerFailure.set(failure);
            }
        });
        try {
            worker.join();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("worker verification was interrupted", interrupted);
        }
        if (workerFailure.get() != null) throw new AssertionError("worker snapshot read failed", workerFailure.get());
        snapshot.close();
        expectThrows(IllegalStateException.class, () -> snapshot.blockStateId(0, 0, 0),
                "closed snapshot remained readable");
        RtSnapshotFactorySnapshot diagnostics = factory.snapshot();
        check(diagnostics.activeLeases() == 0 && diagnostics.released() == 1L,
                "normal close did not clear lease debt");
        check(!diagnostics.gateFailed(), "valid immutable capture failed G5");
        RtSnapshotTraceEntry trace = factory.traceEntry(0L);
        check(trace != null && trace.status() == RtSnapshotCaptureStatus.CAPTURED
                        && trace.dependencyFingerprint() != 0L,
                "capture trace cannot explain the admission");
    }

    private static void maximumAndEmptySectionsAreDeterministic() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        long sectionKey = SectionPos.asLong(0, 0, 0);
        RtSnapshotTestSource source = new RtSnapshotTestSource();
        source.maximumBlockEntities = true;
        RtSnapshotFactory factory = new RtSnapshotFactory(fixture.registry, source, () -> 0L, 1, 16);
        RtSectionSnapshot first = required(factory.captureSection(sectionKey));
        check(first.blockEntityCount() == 4096, "maximum Section BE set was truncated");
        long seed = first.modelSeed(15, 15, 15);
        first.close();
        RtSectionSnapshot second = required(factory.captureSection(sectionKey));
        check(second.modelSeed(15, 15, 15) == seed,
                "same Section/model seed did not reproduce after slot reuse");
        check(second.blockEntityCount() == 4096, "slot reuse retained a wrong BE count");
        second.close();

        source.maximumBlockEntities = false;
        source.revision = 0;
        RtSectionSnapshot emptySemantic = required(factory.captureSection(sectionKey));
        check(emptySemantic.blockStateId(0, 0, 0) >= 0, "empty/legal ID path became invalid");
        emptySemantic.close();
        check(factory.snapshot().activeLeases() == 0, "maximum/empty cases leaked a lease");
    }

    private static void staleDependencyAfterCopyIsRejected() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        long sectionKey = SectionPos.asLong(0, 0, 0);
        RtSnapshotTestSource source = new RtSnapshotTestSource();
        source.afterSectionCopy = () -> {
            fixture.blockChanged(new BlockPos(1, 1, 1));
            fixture.flush();
        };
        RtSnapshotFactory factory = new RtSnapshotFactory(fixture.registry, source, () -> 0L, 1, 16);
        RtSnapshotCaptureResult<RtSectionSnapshot> result = factory.captureSection(sectionKey);
        check(result.status() == RtSnapshotCaptureStatus.STALE && result.snapshot() == null,
                "dependency mutation during copy published a stale snapshot");
        check(factory.snapshot().activeLeases() == 0, "stale completion leaked its pool slot");
    }

    private static void incompleteDuplicateAndExceptionalSourcesReleaseLeases() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        long sectionKey = SectionPos.asLong(0, 0, 0);

        RtSnapshotTestSource incomplete = new RtSnapshotTestSource();
        incomplete.omitLastVoxel = true;
        RtSnapshotFactory incompleteFactory = new RtSnapshotFactory(fixture.registry, incomplete, () -> 0L, 1, 16);
        check(incompleteFactory.captureSection(sectionKey).status() == RtSnapshotCaptureStatus.INVALID_SOURCE,
                "incomplete halo was accepted");
        check(incompleteFactory.snapshot().activeLeases() == 0, "incomplete source leaked a lease");

        RtSnapshotTestSource duplicate = new RtSnapshotTestSource();
        duplicate.duplicateFirstVoxel = true;
        RtSnapshotFactory duplicateFactory = new RtSnapshotFactory(fixture.registry, duplicate, () -> 0L, 1, 16);
        check(duplicateFactory.captureSection(sectionKey).status() == RtSnapshotCaptureStatus.INVALID_SOURCE,
                "duplicate voxel write was accepted");
        check(duplicateFactory.snapshot().activeLeases() == 0, "duplicate source leaked a lease");

        RtSnapshotTestSource argbModelTint = new RtSnapshotTestSource();
        argbModelTint.invalidModelTint = true;
        RtSnapshotFactory argbModelTintFactory =
                new RtSnapshotFactory(fixture.registry, argbModelTint, () -> 0L, 1, 16);
        RtSnapshotCaptureResult<RtSectionSnapshot> argbModelTintResult =
                argbModelTintFactory.captureSection(sectionKey);
        check(argbModelTintResult.status() == RtSnapshotCaptureStatus.INVALID_SOURCE
                        && argbModelTintResult.failureStage() == RtSnapshotFailureStage.POST_VALIDATION,
                "strict RGB24 writer accepted an unnormalized ARGB model tint");
        check(argbModelTintFactory.snapshot().activeLeases() == 0,
                "invalid ARGB source leaked its acquired snapshot slot");

        RtSnapshotTestSource throwing = new RtSnapshotTestSource();
        throwing.sectionFailure = new RtSnapshotSourceException(
                RtSnapshotFailureStage.LIGHT,
                new RuntimeException("injected source failure")
        );
        RtSnapshotFactory throwingFactory = new RtSnapshotFactory(fixture.registry, throwing, () -> 0L, 1, 16);
        RtSnapshotCaptureResult<RtSectionSnapshot> throwingResult =
                throwingFactory.captureSection(sectionKey);
        check(throwingResult.status() == RtSnapshotCaptureStatus.SOURCE_FAILURE
                        && throwingResult.failureStage() == RtSnapshotFailureStage.LIGHT
                        && throwingResult.dependencyFingerprint() != 0L,
                "source exception was not classified");
        RtSnapshotFactorySnapshot failure = throwingFactory.snapshot();
        check(failure.activeLeases() == 0 && failure.sourceFailures() == 1L && failure.gateFailed(),
                "source exception did not close and fail the gate");
        RtSnapshotTraceEntry failureTrace = throwingFactory.traceEntry(0L);
        check(failureTrace != null && failureTrace.failureStage() == RtSnapshotFailureStage.LIGHT
                        && failureTrace.key() == sectionKey,
                "source failure stage or owner key was lost from the bounded trace");
    }

    private static void postCopyAuthorityFailureReleasesLease() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        long sectionKey = SectionPos.asLong(0, 0, 0);
        RtSnapshotAuthority failingAuthority = new RtSnapshotAuthority() {
            @Override
            public RtAuthorityRecordView recordView(RtAuthorityRecordKind kind, long key) {
                return fixture.registry.recordView(kind, key);
            }

            @Override
            public RtSectionContentView sectionContentView(long key) {
                return fixture.registry.sectionContentView(key);
            }

            @Override
            public RtDependencyStamp captureDependencyStamp(long key) {
                return fixture.registry.captureDependencyStamp(key);
            }

            @Override
            public boolean validateDependencyStamp(RtDependencyStamp stamp) {
                throw new RuntimeException("injected post-copy authority failure");
            }

            @Override
            public RtContentTrackerSnapshot contentSnapshot() {
                return fixture.registry.contentSnapshot();
            }
        };
        RtSnapshotFactory factory = new RtSnapshotFactory(
                failingAuthority, new RtSnapshotTestSource(), () -> 0L, 1, 16
        );
        RtSnapshotCaptureResult<RtSectionSnapshot> result = factory.captureSection(sectionKey);
        check(result.status() == RtSnapshotCaptureStatus.SOURCE_FAILURE
                        && result.failureStage() == RtSnapshotFailureStage.POST_VALIDATION,
                "post-copy authority exception was not classified");
        RtSnapshotFactorySnapshot failure = factory.snapshot();
        check(failure.activeLeases() == 0 && failure.sourceFailures() == 1L && failure.gateFailed(),
                "post-copy authority exception leaked its acquired slot");
    }

    private static void poolBackpressureAndLeaseAbaAreClosed() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        long sectionKey = SectionPos.asLong(0, 0, 0);
        RtSnapshotTestSource source = new RtSnapshotTestSource();
        RtSnapshotFactory factory = new RtSnapshotFactory(fixture.registry, source, () -> 0L, 2, 32);
        RtSectionSnapshot first = required(factory.captureSection(sectionKey));
        RtSectionSnapshot second = required(factory.captureSection(sectionKey));
        check(factory.captureSection(sectionKey).status() == RtSnapshotCaptureStatus.BACKPRESSURE,
                "full pool did not reject non-blockingly");
        first.close();
        RtSectionSnapshot replacement = required(factory.captureSection(sectionKey));
        first.close();
        check(replacement.isOpen(), "stale close released a reused slot");
        check(factory.snapshot().duplicateOrStaleReleases() == 1L,
                "stale lease close was not observable");
        replacement.close();
        second.close();
        RtSnapshotFactorySnapshot end = factory.snapshot();
        check(end.activeLeases() == 0 && end.gateFailed(),
                "lease ABA fault was not contained and reported");
    }

    private static void actorSnapshotsValidateIdentityAndPrimitiveShape() {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        RtAuthorityRegistryTestDriver driver = new RtAuthorityRegistryTestDriver(registry);
        driver.level(true);
        long entitySection = SectionPos.asLong(2, 3, 4);
        driver.entityStart(17, 5, entitySection, 101L, 202L);

        long chunkKey = ChunkPos.pack(0, 0);
        long blockPos = new BlockPos(1, 2, 3).asLong();
        world.putChunk(chunkKey, 0, 4);
        driver.chunk(McAuthorityEventType.CHUNK_ADD_HINT, chunkKey);
        world.putBlockEntity(blockPos, 9);
        driver.blockEntity(McAuthorityEventType.BLOCK_ENTITY_ADDED, blockPos, 9);

        RtSnapshotTestSource source = new RtSnapshotTestSource();
        source.entityData = new RtEntitySnapshotData(
                5, 101L, 202L, 1.0, 2.0, 3.0, 40.0F, -10.0F,
                0.5, 1.0, 2.5, 1.5, 3.0, 3.5, 0x00f0_00f0
        );
        source.blockEntityData = new RtBlockEntitySnapshotData(9, 42, 0x00a0_0060);
        RtSnapshotFactory factory = new RtSnapshotFactory(registry, source, () -> 11L, 1, 32);
        RtSnapshotCaptureResult<RtEntitySnapshot> entity = factory.captureEntity(17);
        check(entity.status() == RtSnapshotCaptureStatus.CAPTURED
                        && entity.snapshot().data().x() == 1.0
                        && entity.snapshot().stamp().resources().originEpoch() == 11L,
                "valid entity snapshot was not captured");
        RtSnapshotCaptureResult<RtBlockEntitySnapshot> blockEntity = factory.captureBlockEntity(blockPos);
        check(blockEntity.status() == RtSnapshotCaptureStatus.CAPTURED
                        && blockEntity.snapshot().data().blockStateId() == 42,
                "valid block-entity snapshot was not captured");
        expectThrows(IllegalArgumentException.class,
                () -> new RtBlockEntitySnapshot(entity.snapshot().stamp(), blockEntity.snapshot().data()),
                "block-entity snapshot accepted an entity provenance stamp");

        source.entityData = new RtEntitySnapshotData(
                5, 101L, 999L, Double.NaN, 2.0, 3.0, 0.0F, 0.0F,
                0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0
        );
        check(factory.captureEntity(17).status() == RtSnapshotCaptureStatus.INVALID_SOURCE,
                "wrong UUID/non-finite entity data was accepted");
        check(factory.captureEntity(-1).status() == RtSnapshotCaptureStatus.INVALID_SOURCE,
                "negative entity ID reached the live snapshot source");

        RtSnapshotFactory invalidEpoch = new RtSnapshotFactory(registry, source, () -> -1L, 1, 16);
        check(invalidEpoch.captureEntity(17).status() == RtSnapshotCaptureStatus.INVALID_SOURCE,
                "negative actor origin epoch was not rejected before publication");

        source.actorError = new AssertionError("injected fatal actor failure");
        expectThrows(AssertionError.class, () -> factory.captureEntity(17),
                "G5 swallowed a fatal actor source error as a recoverable rejection");
    }

    private static void isolatedLiveCaptureAuditClosesEveryLease() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        RtSnapshotFactory factory = new RtSnapshotFactory(
                fixture.registry, new RtSnapshotTestSource(), () -> 0L, 1, 16
        );
        RtSnapshotCaptureAuditor audit = new RtSnapshotCaptureAuditor(
                fixture.registry, factory, 1
        );
        audit.maintain();
        RtSnapshotCaptureAuditSnapshot evidence = audit.snapshot();
        RtSnapshotFactorySnapshot snapshots = factory.snapshot();
        check(evidence.targetReached() && evidence.captured() == 1L
                        && evidence.captureAttempts() == 1L && !evidence.gateFailed(),
                "isolated G5 live-chain audit did not capture one ready Section: " + evidence);
        check(snapshots.captured() == 1L && snapshots.released() == 1L
                        && snapshots.activeLeases() == 0 && !snapshots.gateFailed(),
                "isolated G5 live-chain audit leaked or lost its snapshot lease: " + snapshots);
    }

    private static void fatalErrorsPropagateAfterOwnedLeaseCleanup() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        RtSnapshotTestSource source = new RtSnapshotTestSource();
        source.sectionError = new AssertionError("injected fatal Section failure");
        RtSnapshotFactory factory = new RtSnapshotFactory(
                fixture.registry, source, () -> 0L, 1, 16
        );
        expectThrows(AssertionError.class,
                () -> factory.captureSection(SectionPos.asLong(0, 0, 0)),
                "G5 swallowed a fatal Section source error as SOURCE_FAILURE");
        RtSnapshotFactorySnapshot after = factory.snapshot();
        check(after.activeLeases() == 0 && after.released() == 1L,
                "fatal Section source error leaked its acquired pool slot: " + after);
    }

    private static void wrongThreadIsTerminalAndTraceable() throws InterruptedException {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        RtSnapshotTestSource source = new RtSnapshotTestSource();
        RtSnapshotFactory factory = new RtSnapshotFactory(fixture.registry, source, () -> 0L, 1, 16);
        RtSectionSnapshot ownerSnapshot = required(factory.captureSection(SectionPos.asLong(0, 0, 0)));
        ownerSnapshot.close();
        AtomicReference<RtSnapshotCaptureResult<RtSectionSnapshot>> result = new AtomicReference<>();
        Thread wrong = Thread.ofPlatform().start(
                () -> result.set(factory.captureSection(SectionPos.asLong(0, 0, 0)))
        );
        wrong.join();
        check(result.get().status() == RtSnapshotCaptureStatus.WRONG_THREAD,
                "cross-thread factory mutation was accepted");
        check(factory.snapshot().gateFailed(), "wrong-thread attempt did not fail G5");
        RtSnapshotTraceEntry trace = factory.traceEntry(1L);
        check(trace != null && trace.status() == RtSnapshotCaptureStatus.WRONG_THREAD,
                "wrong-thread fault was not retained in bounded trace");
    }

    private static void traceOverwriteAndShutdownAreExact() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        long sectionKey = SectionPos.asLong(0, 0, 0);
        RtSnapshotTestSource source = new RtSnapshotTestSource();
        RtSnapshotFactory factory = new RtSnapshotFactory(fixture.registry, source, () -> 0L, 1, 4);
        for (int index = 0; index < 6; index++) {
            required(factory.captureSection(sectionKey)).close();
        }
        RtSnapshotFactorySnapshot overwritten = factory.snapshot();
        check(overwritten.traceSequence() == 6L && overwritten.traceOverwritten() == 2L,
                "trace overwrite accounting diverged from its fixed capacity");
        check(factory.traceEntry(0L) == null && factory.traceEntry(1L) == null,
                "overwritten trace entries remained observable");
        check(factory.traceEntry(2L) != null && factory.traceEntry(5L) != null,
                "retained trace window lost a published entry");

        factory.close();
        RtSnapshotFactorySnapshot cleanClose = factory.snapshot();
        check(cleanClose.closed() && !cleanClose.gateFailed() && cleanClose.activeLeases() == 0,
                "zero-debt factory shutdown was not clean");
        check(factory.captureSection(sectionKey).status() == RtSnapshotCaptureStatus.CLOSED,
                "closed factory accepted a new capture");
        check(factory.snapshot().closedAttempts() == 1L,
                "post-close capture was not diagnosed exactly once");

        RtSnapshotFactory debtFactory = new RtSnapshotFactory(fixture.registry, source, () -> 0L, 1, 4);
        RtSectionSnapshot outstanding = required(debtFactory.captureSection(sectionKey));
        debtFactory.close();
        RtSnapshotFactorySnapshot debt = debtFactory.snapshot();
        check(debt.closed() && debt.gateFailed() && debt.activeLeases() == 1,
                "shutdown concealed an outstanding Section lease");
        outstanding.close();
        check(debtFactory.snapshot().activeLeases() == 0,
                "late worker cleanup did not return the outstanding shutdown lease");
    }

    private static PerformanceSample performanceAndAllocationGate() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        RtSnapshotTestSource source = new RtSnapshotTestSource();
        RtSnapshotFactory factory = new RtSnapshotFactory(fixture.registry, source, () -> 0L, 4, 2048);
        long sectionKey = SectionPos.asLong(0, 0, 0);
        for (int index = 0; index < 100; index++) required(factory.captureSection(sectionKey)).close();

        ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long threadId = Thread.currentThread().threadId();
        boolean allocationSupported = bean.isThreadAllocatedMemorySupported();
        if (allocationSupported && !bean.isThreadAllocatedMemoryEnabled()) {
            bean.setThreadAllocatedMemoryEnabled(true);
        }
        long allocatedBefore = allocationSupported ? bean.getThreadAllocatedBytes(threadId) : -1L;
        int captures = 1_000;
        long started = System.nanoTime();
        for (int index = 0; index < captures; index++) {
            RtSectionSnapshot snapshot = required(factory.captureSection(sectionKey));
            check(snapshot.blockStateId(index & 15, index >>> 4 & 15, index >>> 8 & 15) >= 0,
                    "performance capture produced an invalid value");
            snapshot.close();
        }
        long elapsed = System.nanoTime() - started;
        long allocated = allocationSupported ? bean.getThreadAllocatedBytes(threadId) - allocatedBefore : -1L;
        RtSnapshotFactorySnapshot diagnostics = factory.snapshot();
        long perCapture = allocated < 0L ? -1L : allocated / captures;
        long capturesPerSecond = elapsed == 0L ? Long.MAX_VALUE
                : Math.round(captures * 1_000_000_000.0 / elapsed);
        check(capturesPerSecond >= 1_000L,
                "G4→G5 host capture throughput regressed: " + capturesPerSecond + "/s");
        check(diagnostics.p95DurationUpperBoundNanos() <= 3_000_000L,
                "G5 P95 exceeded 3 ms: " + diagnostics.p95DurationUpperBoundNanos());
        check(perCapture < 0L || perCapture <= 4_096L,
                "G5 allocated more than 4 KiB per capture: " + perCapture);
        check(diagnostics.activeLeases() == 0 && diagnostics.captured() == 1_100L,
                "performance run leaked or lost captures: " + diagnostics);
        check(diagnostics.boundedPoolBytes() <= 8L * 1024L * 1024L,
                "default test pool exceeded the declared 8 MiB bound");
        check(diagnostics.boundedTotalPayloadBytes() <= 16L * 1024L * 1024L
                        && diagnostics.boundedTotalPayloadBytes()
                        == diagnostics.boundedPoolBytes() + diagnostics.boundedTraceBytes(),
                "G5 fixed primitive payload is unbounded or internally inconsistent");
        check(!diagnostics.gateFailed(), "valid performance workload failed G5");
        return new PerformanceSample(
                captures, elapsed, capturesPerSecond, allocated, perCapture,
                diagnostics.p95DurationUpperBoundNanos(), diagnostics.maximumDurationNanos(),
                diagnostics.secondMaximumDurationNanos(), diagnostics.boundedPoolBytes()
        );
    }

    private static RtContentDependencySelfTest.Fixture readyFixture() {
        RtContentDependencySelfTest.Fixture fixture = new RtContentDependencySelfTest.Fixture();
        fixture.activateLevel();
        long chunkKey = ChunkPos.pack(0, 0);
        long sectionKey = SectionPos.asLong(0, 0, 0);
        fixture.world.putChunk(chunkKey, -2, 5);
        fixture.world.setSectionEmpty(sectionKey, false);
        fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
        long ticket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, ticket);
        fixture.fullQueued(chunkKey, ticket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, ticket, true);
        fixture.commitBoundary();
        fixture.flush();
        check(fixture.registry.sectionContentView(sectionKey).ready(),
                "G5 fixture did not reach G4 ready");
        // Exercise the production G4 admission path after the initial light/content batch has
        // converged; direct queue insertion would hide regressions in authority fanout.
        fixture.blockChanged(new BlockPos(1, 1, 1));
        fixture.flush();
        check(fixture.registry.readySectionDebt() > 0,
                "G5 fixture bypassed the G4 ready owner");
        return fixture;
    }

    private static RtSectionSnapshot required(RtSnapshotCaptureResult<RtSectionSnapshot> result) {
        check(result.status() == RtSnapshotCaptureStatus.CAPTURED,
                "expected capture, got " + result.status());
        return result.snapshot();
    }

    private record PerformanceSample(
            int captures,
            long elapsedNanos,
            long capturesPerSecond,
            long allocatedBytes,
            long allocatedBytesPerCapture,
            long p95Nanos,
            long maximumNanos,
            long secondMaximumNanos,
            long poolBytes
    ) {
    }
}
