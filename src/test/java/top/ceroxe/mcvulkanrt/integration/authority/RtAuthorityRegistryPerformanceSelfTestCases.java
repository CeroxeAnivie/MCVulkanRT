package top.ceroxe.mcvulkanrt.integration.authority;

import com.sun.management.ThreadMXBean;

import java.lang.management.ManagementFactory;
import java.util.Arrays;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;

final class RtAuthorityRegistryPerformanceSelfTestCases {
    private static final int BATCH = McAuthorityObserverHub.MAX_DRAIN_PER_TICK;
    // Graal's tiered compilation can otherwise finish inside the measured first batch after
    // a clean compile. Keep thresholds strict and warm the exact G2->G3 path to steady state.
    private static final int WARMUP_EVENTS = 1_000_000;
    private static final int MEASURED_EVENTS = 2_000_000;
    private static final int CHUNK_BURST_WARMUP_SAMPLES = 3;
    private static final long MINIMUM_EVENTS_PER_SECOND = 1_500_000L;
    private static final long MAXIMUM_BATCH_NANOS = 5_000_000L;

    private RtAuthorityRegistryPerformanceSelfTestCases() {
    }

    static PerformanceSample run() {
        RtAuthorityRegistry registry = new RtAuthorityRegistry(new FakeAuthorityWorldView());
        McAuthorityObserverHub hub = new McAuthorityObserverHub(1 << 13, registry);
        offer(hub, McAuthorityEventType.LEVEL_CHANGED, 1, 0L, 0L, 0L, 0L, 0L);
        offer(hub, McAuthorityEventType.ENTITY_TRACKING_STARTED, 0, 77L, 0L, 4L, 701L, 702L);
        check(hub.drain(BATCH) == 2, "joint performance setup drain failed");

        ThreadMXBean bean = allocationBean();
        runMoves(hub, WARMUP_EVENTS, null);
        long threadId = Thread.currentThread().threadId();
        BatchTimingAccumulator measuredBatches = new BatchTimingAccumulator(
                (MEASURED_EVENTS + BATCH - 1) / BATCH
        );
        long allocatedBefore = bean == null ? -1L : bean.getThreadAllocatedBytes(threadId);
        long started = System.nanoTime();
        runMoves(hub, MEASURED_EVENTS, measuredBatches);
        long elapsed = System.nanoTime() - started;
        long allocated = bean == null ? -1L : bean.getThreadAllocatedBytes(threadId) - allocatedBefore;
        BatchTiming maximumBatch = measuredBatches.snapshot();
        long eventsPerSecond = MEASURED_EVENTS * 1_000_000_000L / elapsed;

        check(eventsPerSecond >= MINIMUM_EVENTS_PER_SECOND,
                "joint G2-G3 throughput below gate: " + eventsPerSecond);
        check(maximumBatch.p95WallNanos() <= MAXIMUM_BATCH_NANOS,
                "joint G2-G3 4096-event P95 exceeded gate: " + maximumBatch);
        check(allocated < 0L || allocated <= 65_536L,
                "joint G2-G3 hot path allocated " + allocated + " bytes");
        McAuthorityObserverSnapshot transport = hub.snapshot();
        RtAuthorityRegistrySnapshot authority = hub.registrySnapshot();
        check(transport.queueDepth() == 0L && !transport.gateFailed(),
                "joint performance left G2 debt/failure");
        check(authority != null && !authority.gateFailed() && authority.activeEntities() == 1,
                "joint performance corrupted G3 membership");
        check(authority.entitySectionMoves() == WARMUP_EVENTS + MEASURED_EVENTS - 1L,
                "joint performance move accounting mismatch");
        // Entity movement and Chunk admission compile different owner-query/map-growth paths.
        // Graal may enqueue level-4 compilation near the end of the first full burst, so a
        // single warmup can still leave compilation and uncommon-trap recovery inside the next
        // measured sample. Fixed, unmeasured, same-shape samples let that work finish without
        // retrying until a favorable result or weakening the wall-time gate.
        for (int sample = 0; sample < CHUNK_BURST_WARMUP_SAMPLES; sample++) {
            chunkBurstSample(false);
        }
        ChunkBurstSample chunkBurst = chunkBurstSample(true);
        return new PerformanceSample(
                MEASURED_EVENTS,
                elapsed,
                eventsPerSecond,
                allocated,
                maximumBatch.wallNanos(),
                maximumBatch.secondWallNanos(),
                maximumBatch.p95WallNanos(),
                chunkBurst.events(),
                chunkBurst.allocatedBytes(),
                chunkBurst.maximumBatchWallNanos(),
                chunkBurst.secondMaximumBatchWallNanos(),
                chunkBurst.p95BatchWallNanos(),
                chunkBurst.reconciliationPasses(),
                chunkBurst.maximumReconciliationNanos(),
                chunkBurst.secondMaximumReconciliationNanos(),
                chunkBurst.p95ReconciliationNanos(),
                chunkBurst.maximumPendingChunks()
        );
    }

    private static ChunkBurstSample chunkBurstSample(boolean enforcePerformanceGate) {
        FakeAuthorityWorldView world = new FakeAuthorityWorldView();
        RtAuthorityRegistry registry = new RtAuthorityRegistry(world);
        McAuthorityObserverHub hub = new McAuthorityObserverHub(1 << 14, registry);
        offer(hub, McAuthorityEventType.LEVEL_CHANGED, 1, 0L, 0L, 0L, 0L, 0L);
        int radius = 32;
        int chunks = 0;
        long ticket = 1L;
        for (int z = -radius; z <= radius; z++) {
            for (int x = -radius; x <= radius; x++) {
                long chunkKey = net.minecraft.world.level.ChunkPos.pack(x, z);
                world.putChunk(chunkKey, -4, 24);
                offer(hub, McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L, 0L);
                offer(hub, McAuthorityEventType.CHUNK_PACKET_APPLIED, 0, chunkKey, 0L, ticket++, 0L, 0L);
                chunks++;
            }
        }
        BatchTimingAccumulator batchTiming = new BatchTimingAccumulator(1 << 13);
        ThreadMXBean bean = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long allocatedBefore = bean == null ? -1L : bean.getThreadAllocatedBytes(threadId);
        int drainedTotal = 0;
        while (hub.queueDepth() != 0L || registry.pendingReconciliations() != 0
                || registry.pendingContentEvents() != 0) {
            long rawDepthBefore = hub.queueDepth();
            long startedWall = System.nanoTime();
            int drained = hub.drainAvailableBounded();
            batchTiming.record(System.nanoTime() - startedWall);
            check(drained >= 0 && drained <= BATCH, "chunk burst violated bounded drain");
            check(rawDepthBefore == 0L || drained > 0, "chunk burst raw debt made no progress");
            drainedTotal += drained;
        }
        long allocated = bean == null ? -1L : bean.getThreadAllocatedBytes(threadId) - allocatedBefore;
        BatchTiming measuredTiming = batchTiming.snapshot();
        RtAuthorityRegistrySnapshot snapshot = hub.registrySnapshot();
        check(snapshot != null && !snapshot.gateFailed(), "chunk burst failed G3 gate");
        check(snapshot.pendingChunks() == 0 && snapshot.pendingSections() == 0
                        && snapshot.pendingBlockEntities() == 0,
                "chunk burst left G3 reconciliation debt");
        check(snapshot.activeChunks() == chunks, "chunk burst lost Chunk membership");
        check(snapshot.activeSections() == chunks * 24, "chunk burst lost Section membership");
        check(drainedTotal == chunks * 2 + 1, "chunk burst event conservation mismatch");
        if (enforcePerformanceGate) {
            check(measuredTiming.p95WallNanos() <= 3_000_000L,
                    "chunk burst P95 exceeded 3ms: " + measuredTiming);
            check(snapshot.p95ReconciliationNanos() <= 1_500_000L,
                    "chunk burst reconciliation P95 overshot budget: p95="
                            + snapshot.p95ReconciliationNanos() + ", max="
                            + snapshot.maximumReconciliationNanos());
        }
        return new ChunkBurstSample(
                drainedTotal,
                allocated,
                measuredTiming.wallNanos(),
                measuredTiming.secondWallNanos(),
                measuredTiming.p95WallNanos(),
                snapshot.reconciliationPasses(),
                snapshot.maximumReconciliationNanos(),
                snapshot.secondMaximumReconciliationNanos(),
                snapshot.p95ReconciliationNanos(),
                snapshot.maximumPendingChunks()
        );
    }

    private static void runMoves(
            McAuthorityObserverHub hub,
            int events,
            BatchTimingAccumulator batchTiming
    ) {
        int offered = 0;
        while (offered < events) {
            int count = Math.min(BATCH, events - offered);
            for (int index = 0; index < count; index++) {
                long section = (offered + index) & 1L;
                offer(
                        hub,
                        McAuthorityEventType.ENTITY_SECTION_CHANGED,
                        0,
                        77L,
                        section,
                        701L,
                        702L,
                        0L
                );
            }
            long startedWall = batchTiming == null ? 0L : System.nanoTime();
            check(hub.drain(BATCH) == count, "joint performance batch drain mismatch");
            if (batchTiming != null) {
                batchTiming.record(System.nanoTime() - startedWall);
            }
            offered += count;
        }
    }

    private static void offer(
            McAuthorityObserverHub hub,
            McAuthorityEventType type,
            int flags,
            long subject,
            long secondary,
            long payload0,
            long payload1,
            long payload2
    ) {
        check(hub.observe(
                type,
                flags,
                subject,
                secondary,
                payload0,
                payload1,
                payload2,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        ), "joint performance queue overflow");
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean management = ManagementFactory.getThreadMXBean();
        if (!(management instanceof ThreadMXBean bean) || !bean.isThreadAllocatedMemorySupported()) {
            return null;
        }
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        return bean;
    }

    private static final class BatchTimingAccumulator {
        private final long[] samples;
        private long maximumWallNanos;
        private long secondWallNanos;
        private int count;

        BatchTimingAccumulator(int capacity) {
            samples = new long[capacity];
        }

        void record(long elapsedNanos) {
            check(count < samples.length, "batch timing sample capacity exhausted");
            samples[count++] = elapsedNanos;
            if (elapsedNanos >= maximumWallNanos) {
                secondWallNanos = maximumWallNanos;
                maximumWallNanos = elapsedNanos;
            } else if (elapsedNanos > secondWallNanos) {
                secondWallNanos = elapsedNanos;
            }
        }

        BatchTiming snapshot() {
            check(count > 0, "batch timing contained no samples");
            Arrays.sort(samples, 0, count);
            int p95Index = Math.max(0, (count * 95 + 99) / 100 - 1);
            return new BatchTiming(maximumWallNanos, secondWallNanos, samples[p95Index]);
        }
    }

    private record BatchTiming(long wallNanos, long secondWallNanos, long p95WallNanos) {
    }

    record PerformanceSample(
            long events,
            long elapsedNanos,
            long eventsPerSecond,
            long allocatedBytes,
            long maximumBatchWallNanos,
            long secondMaximumBatchWallNanos,
            long p95BatchWallNanos,
            long chunkBurstEvents,
            long chunkBurstAllocatedBytes,
            long chunkBurstMaximumBatchWallNanos,
            long chunkBurstSecondMaximumBatchWallNanos,
            long chunkBurstP95BatchWallNanos,
            long chunkBurstReconciliationPasses,
            long chunkBurstMaximumReconciliationNanos,
            long chunkBurstSecondMaximumReconciliationNanos,
            long chunkBurstP95ReconciliationNanos,
            int chunkBurstMaximumPendingChunks
    ) {
    }

    record ChunkBurstSample(
            long events,
            long allocatedBytes,
            long maximumBatchWallNanos,
            long secondMaximumBatchWallNanos,
            long p95BatchWallNanos,
            long reconciliationPasses,
            long maximumReconciliationNanos,
            long secondMaximumReconciliationNanos,
            long p95ReconciliationNanos,
            int maximumPendingChunks
    ) {
    }
}
