package top.ceroxe.mcvulkanrt.integration.authority;

import com.sun.management.ThreadMXBean;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

import java.lang.management.ManagementFactory;
import java.util.Arrays;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;

final class RtContentDependencyPerformanceSelfTestCases {
    private static final int BATCH = 1 << 12;
    private static final int WARMUP_EVENTS = 250_000;
    private static final int MEASURED_EVENTS = 1_000_000;
    private static final long MINIMUM_EVENTS_PER_SECOND = 1_000_000L;
    private static final long MAXIMUM_P95_BATCH_NANOS = 5_000_000L;

    private RtContentDependencyPerformanceSelfTestCases() {
    }

    static PerformanceSample run() {
        RtContentDependencySelfTest.Fixture fixture = readyFixture();
        runBlockEvents(fixture, WARMUP_EVENTS, null);
        ThreadMXBean bean = allocationBean();
        long threadId = Thread.currentThread().threadId();
        long allocatedBefore = bean == null ? -1L : bean.getThreadAllocatedBytes(threadId);
        BatchTimings timings = new BatchTimings((MEASURED_EVENTS + BATCH - 1) / BATCH);
        long started = System.nanoTime();
        runBlockEvents(fixture, MEASURED_EVENTS, timings);
        long elapsed = System.nanoTime() - started;
        long allocated = bean == null ? -1L : bean.getThreadAllocatedBytes(threadId) - allocatedBefore;
        TimingSample timing = timings.snapshot();
        long eventsPerSecond = MEASURED_EVENTS * 1_000_000_000L / elapsed;
        check(eventsPerSecond >= MINIMUM_EVENTS_PER_SECOND,
                "G4 block throughput below gate: " + eventsPerSecond);
        check(timing.p95Nanos <= MAXIMUM_P95_BATCH_NANOS,
                "G4 4096-event P95 exceeded gate: " + timing);
        check(allocated < 0L || allocated <= 65_536L,
                "G4 primitive block hot path allocated " + allocated + " bytes");
        RtContentTrackerSnapshot snapshot = fixture.registry.contentSnapshot();
        check(!snapshot.gateFailed() && snapshot.pendingContentEvents() == 0,
                "G4 performance run left debt/failure");
        return new PerformanceSample(
                MEASURED_EVENTS,
                elapsed,
                eventsPerSecond,
                allocated,
                timing.p95Nanos,
                timing.maximumNanos
        );
    }

    private static RtContentDependencySelfTest.Fixture readyFixture() {
        RtContentDependencySelfTest.Fixture fixture = new RtContentDependencySelfTest.Fixture();
        fixture.activateLevel();
        long chunkKey = ChunkPos.pack(0, 0);
        fixture.world.putChunk(chunkKey, -2, 5);
        fixture.event(McAuthorityEventType.CHUNK_ADD_HINT, 0, chunkKey, 0L, 0L, 0L);
        long ticket = fixture.nextTicket();
        fixture.fullPacket(chunkKey, ticket);
        fixture.fullQueued(chunkKey, ticket, -3, 0b111_1111L);
        fixture.lightApplied(chunkKey, ticket, true);
        fixture.commitBoundary();
        fixture.flush();
        return fixture;
    }

    private static void runBlockEvents(
            RtContentDependencySelfTest.Fixture fixture,
            int count,
            BatchTimings timings
    ) {
        int emitted = 0;
        BlockPos position = new BlockPos(8, 8, 8);
        while (emitted < count) {
            int batch = Math.min(BATCH, count - emitted);
            long started = timings == null ? 0L : System.nanoTime();
            for (int index = 0; index < batch; index++) fixture.blockChanged(position);
            fixture.flush();
            if (timings != null) timings.record(System.nanoTime() - started);
            emitted += batch;
        }
    }

    private static ThreadMXBean allocationBean() {
        java.lang.management.ThreadMXBean management = ManagementFactory.getThreadMXBean();
        if (!(management instanceof ThreadMXBean bean) || !bean.isThreadAllocatedMemorySupported()) {
            return null;
        }
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        return bean;
    }

    private static final class BatchTimings {
        private final long[] samples;
        private long maximum;
        private int count;

        BatchTimings(int capacity) {
            samples = new long[capacity];
        }

        void record(long nanos) {
            samples[count++] = nanos;
            if (nanos > maximum) maximum = nanos;
        }

        TimingSample snapshot() {
            Arrays.sort(samples, 0, count);
            int index = Math.max(0, (count * 95 + 99) / 100 - 1);
            return new TimingSample(samples[index], maximum);
        }
    }

    private record TimingSample(long p95Nanos, long maximumNanos) {
    }

    record PerformanceSample(
            long events,
            long elapsedNanos,
            long eventsPerSecond,
            long allocatedBytes,
            long p95BatchNanos,
            long maximumBatchNanos
    ) {
    }
}
