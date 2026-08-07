package top.ceroxe.mcvulkanrt.integration.lifecycle;

import top.ceroxe.rt.renderer.api.RayTracingRenderer;
import top.ceroxe.rt.renderer.api.SceneTransaction;
import top.ceroxe.rt.renderer.api.interop.vulkan.VulkanFrameInterop;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.lang.reflect.Field;

final class RtLifecycleConcurrencySelfTestCases {
    private static final int PRODUCERS = 8;
    private static final int COMMANDS_PER_PRODUCER = 2_000;
    private static final int PERFORMANCE_COMMANDS = 100_000;
    // Local three-run post-fix baseline: 1.12M-1.42M commands/s. A 600k floor leaves
    // substantial CI/JIT headroom while rejecting the multi-fold regressions the old 50k gate hid.
    private static final long MINIMUM_HOST_COMMANDS_PER_SECOND = 600_000L;

    private RtLifecycleConcurrencySelfTestCases() {
    }

    static PerformanceSample runAll() throws Exception {
        boundedQueueRejectsWithoutBlocking();
        gpuFramePollRemainsOnSingleWriter();
        availableGpuFramePublishesLeaseDebtImmediately();
        closeCompletionFollowsWorkerTermination();
        concurrentProducersRemainSingleWriter();
        wrappedTraceNeverPublishesTornEntries();
        stalledTraceWriterCannotBlockRingWrap();
        return measureHostLaneThroughput();
    }

    private static void availableGpuFramePublishesLeaseDebtImmediately() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        renderer.makeGpuFrameAvailable(17L);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 16, 128, true);
        RtLifecycleTestSupport.start(lifecycle);
        VulkanFrameInterop.FramePollResult result = RtLifecycleTestSupport.await(lifecycle.pollLatestGpuFrame());
        RtLifecycleTestSupport.require(result instanceof VulkanFrameInterop.FrameAvailable,
                "fake available frame was not handed out");
        RtLifecycleTestSupport.require(lifecycle.snapshot().outstandingGpuFrameLeases() == 1,
                "available frame completion preceded lease-debt evidence");
        ((VulkanFrameInterop.FrameAvailable) result).lease().close();
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT),
                "released available-frame lease did not close cleanly");
    }

    private static void closeCompletionFollowsWorkerTermination() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 8, 128, true);
        RtLifecycleTestSupport.start(lifecycle);
        RtLifecycleSnapshot closed = lifecycle.closeAsync().await(RtLifecycleTestSupport.TIMEOUT);
        RtLifecycleTestSupport.require(closed.state() == RtLifecycleState.CLOSED
                        && !closed.workerAlive() && closed.cleanupComplete(),
                "close completion did not carry terminal worker/cleanup evidence");
        long closeTraceThread = lifecycle.traceSnapshot().entries().stream()
                .filter(entry -> entry.eventType() == RtLifecycleTrace.EventType.CLOSE_COMPLETED)
                .mapToLong(RtLifecycleTrace.Entry::producerThreadId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("close completion trace was absent"));
        RtLifecycleTestSupport.require(!renderer.mutationThreadIds().contains(closeTraceThread),
                "submission worker published close completion before it terminated");
    }

    private static void stalledTraceWriterCannotBlockRingWrap() throws Exception {
        RtLifecycleTrace trace = new RtLifecycleTrace(64);
        Field stampsField = RtLifecycleTrace.class.getDeclaredField("slotStamp");
        Field sequenceField = RtLifecycleTrace.class.getDeclaredField("nextSequence");
        stampsField.setAccessible(true);
        sequenceField.setAccessible(true);
        ((long[]) stampsField.get(trace))[0] = 1L;
        ((AtomicLong) sequenceField.get(trace)).set(64L);
        long started = System.nanoTime();
        trace.record(RtLifecycleTrace.EventType.COMMAND_QUEUED,
                RtLifecycleTrace.ResultCode.ACCEPTED, RtLifecycleFailureCode.NONE,
                1L, 1L, -1L, 0, 0, 0L, 0);
        long elapsed = System.nanoTime() - started;
        RtLifecycleTestSupport.require(elapsed < TimeUnit.MILLISECONDS.toNanos(100),
                "trace ring blocked behind an unfinished writer");
        RtLifecycleTestSupport.require(trace.droppedCount() == 1L,
                "bounded trace claim did not expose dropped evidence");
    }

    private static void gpuFramePollRemainsOnSingleWriter() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 16, 128, true);
        RtLifecycleTestSupport.start(lifecycle);
        RtCommandAdmission<VulkanFrameInterop.FramePollResult> admission =
                lifecycle.pollLatestGpuFrame();
        RtLifecycleTestSupport.require(admission.accepted(), "GPU frame poll was not admitted");
        RtCompletion<VulkanFrameInterop.FramePollResult> completion = admission.completion();
        RtLifecycleTestSupport.require(
                completion.await(RtLifecycleTestSupport.TIMEOUT)
                        == VulkanFrameInterop.FrameNotReady.INSTANCE,
                "GPU frame poll did not preserve typed not-ready evidence"
        );
        RtLifecycleTestSupport.require(
                completion.commandTimingAvailable()
                        && completion.commandQueueNanosNow() >= 0L
                        && completion.commandExecutionNanosNow() >= 0L,
                "single-writer completion did not publish its coherent queue/execution timing"
        );
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT),
                "GPU frame poll lifecycle did not close cleanly");
        RtLifecycleTestSupport.require(renderer.gpuPollCount() == 1
                        && renderer.maxConcurrentMutations() == 1
                        && renderer.mutationThreadIds().size() == 1,
                "GPU frame poll escaped or overlapped the Provider single-writer lane");
    }

    private static void wrappedTraceNeverPublishesTornEntries() throws Exception {
        final int traceProducers = 4;
        final int recordsPerProducer = 10_000;
        final long subjectMask = 0x1357_2468_0ABC_DEF0L;
        final long resultMask = 0x0246_8ACE_1357_9BDFL;
        final long durationMask = 0x55AA_55AA_55AA_55AAL;
        RtLifecycleTrace trace = new RtLifecycleTrace(64);
        AtomicLong tokens = new AtomicLong(1L);
        AtomicBoolean producing = new AtomicBoolean(true);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Thread> producers = new ArrayList<>(traceProducers);

        Thread snapshotter = Thread.ofPlatform().name("g1-trace-snapshotter").start(() -> {
            try {
                while (producing.get()) {
                    assertCoherentTraceEntries(trace.snapshot(), subjectMask, resultMask, durationMask);
                    Thread.onSpinWait();
                }
            } catch (Throwable traceFailure) {
                failure.compareAndSet(null, traceFailure);
            }
        });
        for (int producer = 0; producer < traceProducers; producer++) {
            Thread thread = Thread.ofPlatform().name("g1-trace-producer-" + producer).unstarted(() -> {
                try {
                    for (int record = 0; record < recordsPerProducer; record++) {
                        long token = tokens.getAndIncrement();
                        trace.record(
                                RtLifecycleTrace.EventType.COMMAND_COMPLETED,
                                RtLifecycleTrace.ResultCode.ACCEPTED,
                                RtLifecycleFailureCode.NONE,
                                token,
                                token ^ subjectMask,
                                token ^ resultMask,
                                (int) token,
                                (int) (token >>> 32),
                                token ^ durationMask,
                                (int) ~token
                        );
                    }
                } catch (Throwable traceFailure) {
                    failure.compareAndSet(null, traceFailure);
                }
            });
            producers.add(thread);
            thread.start();
        }
        for (Thread producer : producers) producer.join(30_000L);
        producing.set(false);
        snapshotter.join(30_000L);
        RtLifecycleTestSupport.require(!snapshotter.isAlive(), "trace snapshotter did not terminate");
        if (failure.get() != null) throw new AssertionError("wrapped trace was incoherent", failure.get());

        RtLifecycleTrace.Snapshot finalSnapshot = trace.snapshot();
        assertCoherentTraceEntries(finalSnapshot, subjectMask, resultMask, durationMask);
        RtLifecycleTestSupport.require(finalSnapshot.inconsistentSlots() == 0L,
                "quiescent wrapped trace retained unpublished slots");
        RtLifecycleTestSupport.require(finalSnapshot.overwrittenCount() > 0L,
                "trace wrap test did not exercise overwrite behavior");
    }

    private static void assertCoherentTraceEntries(
            RtLifecycleTrace.Snapshot snapshot,
            long subjectMask,
            long resultMask,
            long durationMask
    ) {
        for (RtLifecycleTrace.Entry entry : snapshot.entries()) {
            long token = entry.rendererEpoch();
            RtLifecycleTestSupport.require(entry.subjectRevision() == (token ^ subjectMask),
                    "trace subject revision was torn");
            RtLifecycleTestSupport.require(entry.resultRevision() == (token ^ resultMask),
                    "trace result revision was torn");
            RtLifecycleTestSupport.require(entry.queueDepth() == (int) token,
                    "trace queue depth was torn");
            RtLifecycleTestSupport.require(entry.inFlight() == (int) (token >>> 32),
                    "trace in-flight count was torn");
            RtLifecycleTestSupport.require(entry.durationNanos() == (token ^ durationMask),
                    "trace duration was torn");
            RtLifecycleTestSupport.require(entry.flags() == (int) ~token,
                    "trace flags were torn");
            RtLifecycleTestSupport.require(entry.producerThreadId() > 0L,
                    "trace producer thread id was absent");
        }
    }

    private static void boundedQueueRejectsWithoutBlocking() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        renderer.blockApply(entered, release);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 2, 128, true);
        RtLifecycleTestSupport.start(lifecycle);

        RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> inFlight =
                lifecycle.apply(SceneTransaction.empty(1L));
        RtLifecycleTestSupport.require(inFlight.accepted(), "blocking command was rejected");
        RtLifecycleTestSupport.require(entered.await(5, TimeUnit.SECONDS), "blocking command never entered Provider");
        RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> queuedA =
                lifecycle.apply(SceneTransaction.empty(2L));
        RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> queuedB =
                lifecycle.apply(SceneTransaction.empty(3L));
        RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> rejected =
                lifecycle.apply(SceneTransaction.empty(4L));
        RtLifecycleTestSupport.require(queuedA.accepted() && queuedB.accepted(), "bounded queue rejected early");
        RtLifecycleTestSupport.require(!rejected.accepted(), "full bounded queue accepted excess work");
        RtLifecycleTestSupport.require(rejected.failureCode() == RtLifecycleFailureCode.COMMAND_QUEUE_FULL,
                "queue overflow lost structured backpressure");
        for (long revision = 5L; revision < 1_005L; revision++) {
            RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> repeated =
                    lifecycle.apply(SceneTransaction.empty(revision));
            RtLifecycleTestSupport.require(repeated == rejected,
                    "full-queue rejection allocated a new admission object");
        }
        RtLifecycleSnapshot rejectionSnapshot = lifecycle.snapshot();
        RtLifecycleTestSupport.require(rejectionSnapshot.rejectedCommands() == 1_001L,
                "rejection aggregation lost exact backpressure count");
        long rejectionTraceEntries = lifecycle.traceSnapshot().entries().stream()
                .filter(entry -> entry.eventType() == RtLifecycleTrace.EventType.COMMAND_REJECTED)
                .count();
        RtLifecycleTestSupport.require(rejectionTraceEntries > 0L && rejectionTraceEntries <= 32L,
                "backpressure diagnostics were absent or flooded the bounded trace");

        release.countDown();
        inFlight.completion().await(RtLifecycleTestSupport.TIMEOUT);
        queuedA.completion().await(RtLifecycleTestSupport.TIMEOUT);
        queuedB.completion().await(RtLifecycleTestSupport.TIMEOUT);
        RtLifecycleTestSupport.require(lifecycle.snapshot().maxQueueDepth() == 2L, "queue peak was not bounded at capacity");
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "queue test did not close cleanly");
    }

    private static void concurrentProducersRemainSingleWriter() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 1 << 10, 1 << 16, true);
        RtLifecycleTestSupport.start(lifecycle);
        AtomicLong revision = new AtomicLong(1L);
        AtomicReference<Throwable> producerFailure = new AtomicReference<>();
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>(PRODUCERS);

        for (int producer = 0; producer < PRODUCERS; producer++) {
            Thread thread = Thread.ofPlatform().name("g1-producer-" + producer).unstarted(() -> {
                try {
                    start.await();
                    List<RtCompletion<RayTracingRenderer.SceneUpdateResult>> completions =
                            new ArrayList<>(COMMANDS_PER_PRODUCER);
                    for (int command = 0; command < COMMANDS_PER_PRODUCER; command++) {
                        SceneTransaction transaction = SceneTransaction.empty(revision.getAndIncrement());
                        completions.add(admitWithRetry(lifecycle, transaction));
                    }
                    for (RtCompletion<?> completion : completions) {
                        completion.await(RtLifecycleTestSupport.TIMEOUT);
                    }
                } catch (Throwable failure) {
                    producerFailure.compareAndSet(null, failure);
                }
            });
            threads.add(thread);
            thread.start();
        }
        start.countDown();
        for (Thread thread : threads) {
            thread.join(30_000L);
            RtLifecycleTestSupport.require(!thread.isAlive(), "producer did not terminate: " + thread.getName());
        }
        if (producerFailure.get() != null) throw new AssertionError("concurrent producer failed", producerFailure.get());

        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "concurrency test did not close cleanly");
        RtLifecycleTestSupport.require(renderer.applyCount() == PRODUCERS * COMMANDS_PER_PRODUCER,
                "concurrent command count was not conserved");
        RtLifecycleTestSupport.require(renderer.maxConcurrentMutations() == 1, "Provider mutations overlapped");
        RtLifecycleTestSupport.require(renderer.mutationThreadIds().size() == 1,
                "apply/submit/close escaped the single writer thread");
        assertTraceConsistency(lifecycle.traceSnapshot(), PRODUCERS * COMMANDS_PER_PRODUCER);
    }

    private static PerformanceSample measureHostLaneThroughput() throws Exception {
        FakeRayTracingRenderer renderer = new FakeRayTracingRenderer(true);
        RtRendererLifecycle lifecycle = RtLifecycleTestSupport.lifecycle(renderer, 1 << 13, 1 << 19, true);
        RtLifecycleTestSupport.start(lifecycle);
        ArrayDeque<RtCompletion<RayTracingRenderer.SceneUpdateResult>> pending = new ArrayDeque<>(1 << 12);
        long started = System.nanoTime();

        for (long revision = 1L; revision <= PERFORMANCE_COMMANDS; revision++) {
            SceneTransaction transaction = SceneTransaction.empty(revision);
            RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> admission;
            while (!(admission = lifecycle.apply(transaction)).accepted()) {
                RtLifecycleTestSupport.require(admission.failureCode() == RtLifecycleFailureCode.COMMAND_QUEUE_FULL,
                        "throughput admission failed for a non-capacity reason");
                pending.removeFirst().await(RtLifecycleTestSupport.TIMEOUT);
            }
            pending.addLast(admission.completion());
            if (pending.size() == 1 << 12) {
                pending.removeFirst().await(RtLifecycleTestSupport.TIMEOUT);
            }
        }
        while (!pending.isEmpty()) pending.removeFirst().await(RtLifecycleTestSupport.TIMEOUT);
        long elapsedNanos = System.nanoTime() - started;
        long commandsPerSecond = Math.round(PERFORMANCE_COMMANDS * 1_000_000_000.0 / elapsedNanos);
        RtLifecycleSnapshot beforeClose = lifecycle.snapshot();

        RtLifecycleTestSupport.require(commandsPerSecond >= MINIMUM_HOST_COMMANDS_PER_SECOND,
                "host submission lane throughput regressed: " + commandsPerSecond + " commands/s");
        RtLifecycleTestSupport.require(beforeClose.completedCommands() == PERFORMANCE_COMMANDS,
                "throughput command count was not conserved");
        RtLifecycleTestSupport.require(beforeClose.queueDepth() == 0 && beforeClose.inFlight() == 0,
                "throughput test retained command debt");
        RtLifecycleTestSupport.require(lifecycle.closeAndAwait(RtLifecycleTestSupport.TIMEOUT), "throughput lifecycle did not close cleanly");
        RtLifecycleTestSupport.require(lifecycle.traceSnapshot().overwrittenCount() == 0L,
                "throughput trace unexpectedly overwrote evidence");
        return new PerformanceSample(
                PERFORMANCE_COMMANDS,
                elapsedNanos,
                commandsPerSecond,
                beforeClose.maxQueueDepth()
        );
    }

    private static RtCompletion<RayTracingRenderer.SceneUpdateResult> admitWithRetry(
            RtRendererLifecycle lifecycle,
            SceneTransaction transaction
    ) throws Exception {
        while (true) {
            RtCommandAdmission<RayTracingRenderer.SceneUpdateResult> admission = lifecycle.apply(transaction);
            if (admission.accepted()) return admission.completion();
            RtLifecycleTestSupport.require(admission.failureCode() == RtLifecycleFailureCode.COMMAND_QUEUE_FULL,
                    "concurrent admission failed for a non-capacity reason");
            LockSupport.parkNanos(10_000L);
        }
    }

    private static void assertTraceConsistency(RtLifecycleTrace.Snapshot trace, int expectedCommands) {
        RtLifecycleTestSupport.require(trace.inconsistentSlots() == 0L, "trace snapshot contained torn slots");
        RtLifecycleTestSupport.require(trace.overwrittenCount() == 0L, "trace unexpectedly overwrote evidence");
        long completed = trace.entries().stream()
                .filter(entry -> entry.eventType() == RtLifecycleTrace.EventType.COMMAND_COMPLETED)
                .count();
        RtLifecycleTestSupport.require(completed == expectedCommands, "trace command completion count was not conserved");
        Set<Long> completionThreads = new HashSet<>();
        trace.entries().stream()
                .filter(entry -> entry.eventType() == RtLifecycleTrace.EventType.COMMAND_COMPLETED)
                .forEach(entry -> completionThreads.add(entry.producerThreadId()));
        RtLifecycleTestSupport.require(completionThreads.size() == 1,
                "command completion trace came from more than one writer");
    }

    record PerformanceSample(
            int commands,
            long elapsedNanos,
            long commandsPerSecond,
            long maxQueueDepth
    ) {
    }
}
