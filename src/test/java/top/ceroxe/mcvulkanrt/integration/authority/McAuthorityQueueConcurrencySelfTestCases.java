package top.ceroxe.mcvulkanrt.integration.authority;

import com.sun.management.ThreadMXBean;

import java.lang.management.ManagementFactory;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;
import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.offerPattern;

final class McAuthorityQueueConcurrencySelfTestCases {
    private static final int PRODUCERS = 4;
    private static final int EVENTS_PER_PRODUCER = 16_384;
    private static final int PERFORMANCE_EVENTS = 2_000_000;
    private static final long MINIMUM_EVENTS_PER_SECOND = 1_500_000L;

    private McAuthorityQueueConcurrencySelfTestCases() {
    }

    static PerformanceSample runAll() throws InterruptedException {
        multipleProducersPublishUntornFields();
        long allocatedBytes = allocationSample();
        return throughputSample(allocatedBytes);
    }

    private static void multipleProducersPublishUntornFields() throws InterruptedException {
        int total = PRODUCERS * EVENTS_PER_PRODUCER;
        McAuthorityEventQueue queue = new McAuthorityEventQueue(1 << 17);
        CountDownLatch start = new CountDownLatch(1);
        Thread[] producers = new Thread[PRODUCERS];
        AtomicReference<Throwable> failure = new AtomicReference<>();
        for (int producer = 0; producer < PRODUCERS; producer++) {
            int producerId = producer;
            producers[producer] = Thread.ofPlatform().name("g2-producer-" + producer).unstarted(() -> {
                try {
                    start.await();
                    for (int i = 0; i < EVENTS_PER_PRODUCER; i++) {
                        long value = ((long) producerId << 32) | Integer.toUnsignedLong(i);
                        if (!offerPattern(queue, value)) throw new AssertionError("unexpected concurrent overflow");
                    }
                } catch (Throwable producerFailure) {
                    failure.compareAndSet(null, producerFailure);
                }
            });
            producers[producer].start();
        }
        start.countDown();
        for (Thread producer : producers) producer.join();
        if (failure.get() != null) throw new AssertionError("concurrent producer failed", failure.get());

        boolean[][] seen = new boolean[PRODUCERS][EVENTS_PER_PRODUCER];
        long[] expectedSequence = {0L};
        int drained = queue.drainTo((
                sequence, nanos, threadId, type, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        ) -> {
            check(sequence == expectedSequence[0]++, "concurrent sequence mismatch");
            int producer = (int) (subject >>> 32);
            int index = (int) subject;
            check(producer >= 0 && producer < PRODUCERS, "invalid producer payload");
            check(index >= 0 && index < EVENTS_PER_PRODUCER, "invalid producer index");
            check(!seen[producer][index], "duplicate producer event");
            seen[producer][index] = true;
            check(type == McAuthorityEventType.BLOCK_STATE_CHANGED.id(), "concurrent type torn");
            check(flags == (int) subject, "concurrent flags torn");
            check(secondary == (subject ^ 0x1357_9BDF_2468_ACE0L), "concurrent secondary torn");
            check(payload0 == subject + 1L && payload1 == subject + 2L, "concurrent payload head torn");
            check(payload2 == subject + 3L && payload3 == subject + 4L, "concurrent payload middle torn");
            check(payload4 == subject + 5L && payload5 == subject + 6L, "concurrent payload tail torn");
        }, total);
        check(drained == total, "concurrent event conservation failed");
        check(queue.depth() == 0L && queue.overflowCount() == 0L, "concurrent queue debt");
    }

    private static long allocationSample() {
        java.lang.management.ThreadMXBean managementBean = ManagementFactory.getThreadMXBean();
        if (!(managementBean instanceof ThreadMXBean bean) || !bean.isThreadAllocatedMemorySupported()) {
            return -1L;
        }
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);

        McAuthorityEventQueue queue = new McAuthorityEventQueue(1 << 10);
        McAuthorityEventConsumer consumer = (
                sequence, nanos, threadId, type, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        ) -> { };
        for (int warmup = 0; warmup < 100_000; warmup++) {
            check(offerPattern(queue, warmup), "allocation warmup offer failed");
            check(queue.poll(consumer), "allocation warmup poll failed");
        }
        long threadId = Thread.currentThread().threadId();
        long before = bean.getThreadAllocatedBytes(threadId);
        for (int event = 0; event < 250_000; event++) {
            check(offerPattern(queue, event), "allocation sample offer failed");
            check(queue.poll(consumer), "allocation sample poll failed");
        }
        long allocated = bean.getThreadAllocatedBytes(threadId) - before;
        check(allocated <= 16_384L, "authority hot path allocated " + allocated + " bytes");
        return allocated;
    }

    private static PerformanceSample throughputSample(long allocatedBytes) {
        McAuthorityEventQueue queue = new McAuthorityEventQueue(1 << 12);
        McAuthorityEventConsumer consumer = (
                sequence, nanos, threadId, type, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        ) -> { };
        long started = System.nanoTime();
        for (int event = 0; event < PERFORMANCE_EVENTS; event++) {
            check(offerPattern(queue, event), "performance offer failed");
            check(queue.poll(consumer), "performance poll failed");
        }
        long elapsed = System.nanoTime() - started;
        long eventsPerSecond = PERFORMANCE_EVENTS * 1_000_000_000L / elapsed;
        check(eventsPerSecond >= MINIMUM_EVENTS_PER_SECOND,
                "authority throughput below gate: " + eventsPerSecond);
        check(queue.depth() == 0L && queue.overflowCount() == 0L, "performance queue debt");
        return new PerformanceSample(PERFORMANCE_EVENTS, elapsed, eventsPerSecond, allocatedBytes);
    }

    record PerformanceSample(long events, long elapsedNanos, long eventsPerSecond, long allocatedBytes) {
    }
}
