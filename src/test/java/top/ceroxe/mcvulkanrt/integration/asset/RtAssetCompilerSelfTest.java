package top.ceroxe.mcvulkanrt.integration.asset;

import net.minecraft.SharedConstants;
import net.minecraft.core.SectionPos;
import net.minecraft.server.Bootstrap;
import top.ceroxe.mcvulkanrt.integration.authority.RtAssetCompilerTestFixture;
import top.ceroxe.mcvulkanrt.integration.authority.RtAssetPipelineSelfTestCases;
import top.ceroxe.mcvulkanrt.integration.snapshot.RtSectionSnapshot;
import top.ceroxe.rt.renderer.api.MeshAsset;

import java.nio.LongBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** G7 determinism, ownership, stale, backpressure, semantic and performance gate. */
public final class RtAssetCompilerSelfTest {
    private RtAssetCompilerSelfTest() {
    }

    public static void main(String[] args) throws InterruptedException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        long started = System.nanoTime();
        deterministicAssetsAndGenerations();
        staleCompletionIsRejectedOnPollingThread();
        wrongThreadCompletionPollFailsClosed();
        semanticBlockersRemainExplicit();
        invisibleFallbackModelDoesNotCreateGeometryOrBlockers();
        emptyTransitionPreservesOnlyRealAssetIdentity();
        coalescingAndCapacityAreBounded();
        leaseAndShutdownDebtAreVisible();
        RtSectionAssetIdLedgerSelfTestCases.runAll();
        RtAssetPipelineSelfTestCases.runAll();
        PerformanceSample performance = performanceGate();
        System.out.printf(
                "G7_HOST_PASS builds=%d buildsPerSecond=%d p95Nanos=%d maxNanos=%d "
                        + "secondMaxNanos=%d maximumReservedBytes=%d totalNanos=%d%n",
                performance.builds(), performance.buildsPerSecond(), performance.p95Nanos(),
                performance.maximumNanos(), performance.secondMaximumNanos(),
                performance.maximumReservedBytes(), System.nanoTime() - started
        );
    }

    private static void deterministicAssetsAndGenerations() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, false, false);
        check(resources.referenceClosureFingerprint() != 0L, "resource closure has no identity");
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, false, false);
             RtAssetCompiler compiler = new RtAssetCompiler(stamp -> true, 2, 1, 8, 4L << 20, 2L << 20)) {
            RtAssetBuildResult first = built(compiler, fixture.capture());
            MeshAsset firstMesh = first.mesh();
            RtSectionAssetIds firstIds = first.ids();
            check(first.quadCount() == 6 && firstMesh.vertexCount() == 24
                            && firstMesh.triangleCount() == 12,
                    "single cube mesh shape is not exact");
            LongBuffer materials = firstMesh.triangleMaterialIds();
            while (materials.hasRemaining()) check(materials.get() == 2L, "mesh material closure diverged");
            first.close();

            RtAssetBuildResult second = built(compiler, fixture.capture());
            check(firstMesh.equals(second.mesh()), "identical snapshot produced different mesh content");
            check(firstIds.meshId() == second.ids().meshId()
                            && firstIds.instanceId() == second.ids().instanceId(),
                    "stable owner IDs changed across rebuild");
            check(second.ids().assetGeneration() == firstIds.assetGeneration() + 1L,
                    "asset generation did not advance exactly once");
            second.close();
            RtAssetCompilerSnapshot diagnostics = compiler.snapshot();
            check(diagnostics.traceSequence() == 2L
                            && compiler.statusCount(RtAssetBuildStatus.BUILT) == 2L,
                    "built status diagnostics are not exact");
            RtAssetBuildTraceEntry trace = compiler.traceEntry(1L);
            check(trace != null && trace.status() == RtAssetBuildStatus.BUILT
                            && trace.assetGeneration() == 2L
                            && trace.resourceGeneration() == resources.generation(),
                    "G7 trace cannot explain the latest asset generation");
        }
    }

    private static void staleCompletionIsRejectedOnPollingThread() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, false, false);
        AtomicLong validationThread = new AtomicLong();
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, false, false);
             RtAssetCompiler compiler = new RtAssetCompiler(stamp -> {
                 validationThread.set(Thread.currentThread().threadId());
                 return false;
             }, 1, 1, 4, 1L << 20, 1L << 20)) {
            check(compiler.submit(fixture.capture()) == RtAssetSubmissionStatus.ACCEPTED, "stale task not admitted");
            awaitCompleted(compiler);
            check(validationThread.get() == 0L, "G7 worker read mutable completion authority");
            long pollingThread = Thread.currentThread().threadId();
            check(await(compiler).status() == RtAssetBuildStatus.STALE,
                    "stale completion published assets");
            check(validationThread.get() == pollingThread,
                    "completion validity did not run on the polling owner thread");
            check(compiler.snapshot().stableIdEntries() == 0, "stale build retained an ID ledger entry");
            check(compiler.snapshot().reservedResultBytes() == 0L,
                    "stale completion retained result bytes");
        }
    }

    private static void semanticBlockersRemainExplicit() {
        assertStatus(RtAssetTestResources.cube(1L, true, false), false, false,
                RtAssetBuildStatus.BLOCKED_AMBIENT_OCCLUSION);
        assertStatus(RtAssetTestResources.cube(1L, false, true), false, false,
                RtAssetBuildStatus.BLOCKED_ANIMATION_CLOCK);
        assertStatus(RtAssetTestResources.cube(1L, false, false), false, true,
                RtAssetBuildStatus.BLOCKED_FLUID_ASSETS);
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, false, false);
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, false, false);
             RtAssetCompiler compiler = new RtAssetCompiler(stamp -> true)) {
            RtAssetBuildCompletion completion;
            RtSectionSnapshot snapshot = fixture.capture();
            snapshot.close();
            check(compiler.submit(snapshot) == RtAssetSubmissionStatus.INVALID_INPUT,
                    "closed snapshot crossed the G7 ownership boundary");
            completion = compiler.pollCompletion();
            check(completion == null, "invalid input created a completion");
        }
    }

    private static void wrongThreadCompletionPollFailsClosed() throws InterruptedException {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, false, false);
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, false, false);
             RtAssetCompiler compiler = new RtAssetCompiler(stamp -> true)) {
            check(compiler.submit(fixture.capture()) == RtAssetSubmissionStatus.ACCEPTED,
                    "owner-thread test task was not admitted");
            awaitCompleted(compiler);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread wrongThread = Thread.ofPlatform().start(() -> {
                try {
                    compiler.pollCompletion();
                } catch (Throwable expected) {
                    failure.set(expected);
                }
            });
            wrongThread.join(5_000L);
            check(!wrongThread.isAlive() && failure.get() instanceof IllegalStateException,
                    "wrong-thread completion polling did not fail fast");
            check(compiler.snapshot().completed() == 1 && compiler.snapshot().gateFailed(),
                    "wrong-thread polling consumed a completion or hid its failure");
            closeResult(await(compiler));
        }
    }

    private static void invisibleFallbackModelDoesNotCreateGeometryOrBlockers() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cubeWithInvisibleAirFallback(
                1L, true, true
        );
        try (RtAssetCompilerTestFixture fixture =
                     new RtAssetCompilerTestFixture(resources, false, false, false);
             RtAssetCompiler compiler = new RtAssetCompiler(stamp -> true)) {
            check(compiler.submit(fixture.capture()) == RtAssetSubmissionStatus.ACCEPTED,
                    "empty Section was not admitted");
            RtAssetBuildCompletion completion = await(compiler);
            check(completion.status() == RtAssetBuildStatus.EMPTY
                            && completion.result() != null
                            && completion.result().quadCount() == 0
                            && !completion.result().hasAssetIdentity()
                            && compiler.snapshot().stableIdEntries() == 0,
                    "invisible fallback model fabricated geometry or a semantic blocker");
            completion.result().close();
        }
    }

    private static void emptyTransitionPreservesOnlyRealAssetIdentity() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, false, false);
        try (RtAssetCompilerTestFixture solid =
                     new RtAssetCompilerTestFixture(resources, false, false);
             RtAssetCompilerTestFixture empty =
                     new RtAssetCompilerTestFixture(resources, false, false, false);
             RtAssetCompiler compiler =
                     new RtAssetCompiler(stamp -> true, 2, 1, 1, 4L << 20, 2L << 20)) {
            RtAssetBuildResult built = built(compiler, solid.capture());
            RtSectionAssetIds builtIds = built.ids();
            built.close();

            check(compiler.submit(empty.capture()) == RtAssetSubmissionStatus.ACCEPTED,
                    "empty replacement was not admitted");
            RtAssetBuildCompletion completion = await(compiler);
            check(completion.status() == RtAssetBuildStatus.EMPTY
                            && completion.result() != null
                            && completion.result().hasAssetIdentity()
                            && completion.result().ids().meshId() == builtIds.meshId()
                            && completion.result().ids().instanceId() == builtIds.instanceId()
                            && completion.result().ids().assetGeneration()
                            == builtIds.assetGeneration() + 1L
                            && compiler.snapshot().stableIdEntries() == 1,
                    "empty replacement lost or duplicated its prior asset removal identity");
            completion.result().close();
        }
    }

    private static void coalescingAndCapacityAreBounded() throws InterruptedException {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, false, false);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, false, false);
             RtAssetCompiler compiler = new RtAssetCompiler(
                     stamp -> true, 2, 1, 8, 4L << 20, 2L << 20,
                     pausedWorkerFactory(entered, release)
             )) {
            check(entered.await(5, TimeUnit.SECONDS), "worker did not reach the test gate");
            check(compiler.submit(fixture.capture()) == RtAssetSubmissionStatus.ACCEPTED, "first task rejected");
            check(compiler.submit(fixture.capture()) == RtAssetSubmissionStatus.COALESCED,
                    "same-owner pending task did not coalesce");
            release.countDown();
            closeResult(await(compiler));
            RtAssetCompilerSnapshot snapshot = compiler.snapshot();
            check(snapshot.coalesced() == 1, "coalescing diagnostics are not exact");
        }

        CountDownLatch capacityEntered = new CountDownLatch(1);
        CountDownLatch capacityRelease = new CountDownLatch(1);
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, false, false);
             RtAssetCompiler compiler = new RtAssetCompiler(
                     stamp -> true, 1, 1, 8, 2L << 20, 2L << 20,
                     pausedWorkerFactory(capacityEntered, capacityRelease)
             )) {
            check(capacityEntered.await(5, TimeUnit.SECONDS), "capacity worker did not reach the test gate");
            check(compiler.submit(fixture.capture()) == RtAssetSubmissionStatus.ACCEPTED, "capacity task rejected");
            RtSectionSnapshot refused = fixture.capture(SectionPos.asLong(0, 1, 0));
            check(compiler.submit(refused) == RtAssetSubmissionStatus.BACKPRESSURE,
                    "building slot did not return non-blocking backpressure");
            refused.close();
            capacityRelease.countDown();
            closeResult(await(compiler));
            check(compiler.snapshot().backpressure() == 1, "backpressure diagnostics are not exact");
        }
    }

    private static void leaseAndShutdownDebtAreVisible() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, false, false);
        RtAssetBuildResult result;
        RtAssetCompiler compiler = new RtAssetCompiler(stamp -> true, 1, 1, 4, 1L << 20, 1L << 20);
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, false, false)) {
            result = built(compiler, fixture.capture());
            compiler.close();
            check(compiler.snapshot().gateFailed(), "shutdown concealed an outstanding result lease");
            result.close();
            check(compiler.snapshot().activeResultLeases() == 0
                            && compiler.snapshot().reservedResultBytes() == 0,
                    "late result close did not clear shutdown debt");
        }
    }

    private static PerformanceSample performanceGate() {
        RtAssetResourceGeneration resources = RtAssetTestResources.cube(1L, false, false);
        int builds = 200;
        RtAssetCompilerSnapshot diagnostics;
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, true, false);
             RtAssetCompiler compiler = new RtAssetCompiler(stamp -> true, 4, 2, 8, 16L << 20, 4L << 20)) {
            for (int index = 0; index < 20; index++) {
                RtAssetBuildResult warmup = built(compiler, fixture.capture());
                warmup.close();
            }
            long started = System.nanoTime();
            for (int index = 0; index < builds; index++) {
                RtAssetBuildResult result = built(compiler, fixture.capture());
                check(result.quadCount() == 1536, "solid Section culling output changed");
                result.close();
            }
            diagnostics = compiler.snapshot();
            long elapsed = System.nanoTime() - started;
            long perSecond = Math.round(builds * 1_000_000_000.0 / elapsed);
            check(perSecond >= 100L, "G7 host build throughput regressed: " + perSecond + "/s");
            check(diagnostics.p95DurationUpperBoundNanos() <= 25_000_000L,
                    "G7 build P95 exceeded 25 ms: " + diagnostics.p95DurationUpperBoundNanos());
            check(!diagnostics.gateFailed() && diagnostics.activeResultLeases() == 0
                            && diagnostics.reservedResultBytes() == 0,
                    "G7 performance workload leaked ownership debt");
            return new PerformanceSample(
                    builds, perSecond, diagnostics.p95DurationUpperBoundNanos(),
                    diagnostics.maximumDurationNanos(), diagnostics.secondMaximumDurationNanos(),
                    diagnostics.maximumReservedResultBytes()
            );
        }
    }

    private static void assertStatus(
            RtAssetResourceGeneration resources,
            boolean fillSection,
            boolean fluidAtOrigin,
            RtAssetBuildStatus expected
    ) {
        try (RtAssetCompilerTestFixture fixture = new RtAssetCompilerTestFixture(resources, fillSection, fluidAtOrigin);
             RtAssetCompiler compiler = new RtAssetCompiler(stamp -> true)) {
            check(compiler.submit(fixture.capture()) == RtAssetSubmissionStatus.ACCEPTED, "blocker task rejected");
            check(await(compiler).status() == expected, "expected blocker " + expected);
        }
    }

    private static RtAssetBuildResult built(RtAssetCompiler compiler, RtSectionSnapshot snapshot) {
        check(compiler.submit(snapshot) == RtAssetSubmissionStatus.ACCEPTED, "build task was not accepted");
        RtAssetBuildCompletion completion = await(compiler);
        check(completion.status() == RtAssetBuildStatus.BUILT, "expected built result: " + completion.status());
        return completion.result();
    }

    private static RtAssetBuildCompletion await(RtAssetCompiler compiler) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        RtAssetBuildCompletion completion;
        while ((completion = compiler.pollCompletion()) == null) {
            if (System.nanoTime() >= deadline) throw new AssertionError("G7 completion timed out");
            Thread.onSpinWait();
        }
        return completion;
    }

    private static void awaitCompleted(RtAssetCompiler compiler) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (compiler.snapshot().completed() == 0) {
            if (System.nanoTime() >= deadline) throw new AssertionError("G7 worker did not complete");
            Thread.onSpinWait();
        }
    }

    private static ThreadFactory pausedWorkerFactory(
            CountDownLatch entered,
            CountDownLatch release
    ) {
        return task -> Thread.ofPlatform().unstarted(() -> {
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("test worker gate timed out");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            task.run();
        });
    }

    private static void closeResult(RtAssetBuildCompletion completion) {
        if (completion.result() != null) completion.result().close();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record PerformanceSample(
            int builds,
            long buildsPerSecond,
            long p95Nanos,
            long maximumNanos,
            long secondMaximumNanos,
            long maximumReservedBytes
    ) {
    }
}
