package top.ceroxe.mcvulkanrt.integration.authority;

import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.check;
import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.expectThrows;
import static top.ceroxe.mcvulkanrt.integration.authority.McAuthorityTestSupport.offerPattern;

final class McAuthorityQueueSelfTestCases {
    private static final McAuthorityEventConsumer NOOP_CONSUMER = (
            sequence, nanos, threadId, type, flags, subject, secondary,
            payload0, payload1, payload2, payload3, payload4, payload5
    ) -> { };

    private McAuthorityQueueSelfTestCases() {
    }

    static void runAll() {
        eventIdsRemainDenseAndMaskSafe();
        rejectsInvalidInputsWithoutDebt();
        preservesEmptyFullAndWrapSemantics();
        defaultCapacityCoversFullViewBurst();
        releasesSlotWhenConsumerFails();
    }

    private static void eventIdsRemainDenseAndMaskSafe() {
        McAuthorityEventType[] types = McAuthorityEventType.values();
        check(types.length <= Long.SIZE, "event type mask overflow");
        for (int index = 0; index < types.length; index++) {
            McAuthorityEventType type = types[index];
            check(type.id() == index + 1, "event ids are not stable and dense");
            check(McAuthorityEventType.fromId(type.id()) == type, "event id lookup mismatch");
        }
        check(McAuthorityEventType.fromId(0) == null, "zero event id accepted");
        check(McAuthorityEventType.fromId(types.length + 1) == null, "high event id accepted");
    }

    private static void defaultCapacityCoversFullViewBurst() {
        int burstEvents = 240_000;
        McAuthorityEventQueue queue = new McAuthorityEventQueue();
        check(queue.capacity() == (1 << 18), "default capacity changed without sizing audit");
        check(McAuthorityEventQueue.LOGICAL_EVENT_BYTES == 96, "logical event bytes mismatch");
        check(McAuthorityEventQueue.STORED_EVENT_BYTES == 88, "stored event bytes mismatch");
        check(McAuthorityEventQueue.RESERVED_PRIMITIVE_BYTES_PER_SLOT == 96,
                "reserved bytes per slot mismatch");
        check(queue.reservedPrimitiveBytes() == 25_165_824L, "reserved primitive bytes mismatch");
        for (int event = 0; event < burstEvents; event++) {
            check(offerPattern(queue, event), "full-view burst overflowed at " + event);
        }
        check(queue.overflowCount() == 0L, "full-view burst overflow counter");
        check(queue.drainTo(NOOP_CONSUMER, burstEvents) == burstEvents, "full-view burst drain");
        check(queue.depth() == 0L, "full-view burst left debt");
    }

    private static void rejectsInvalidInputsWithoutDebt() {
        expectThrows(IllegalArgumentException.class, () -> new McAuthorityEventQueue(0), "zero capacity");
        expectThrows(IllegalArgumentException.class, () -> new McAuthorityEventQueue(63), "small capacity");
        expectThrows(IllegalArgumentException.class, () -> new McAuthorityEventQueue(65), "non-power capacity");

        McAuthorityEventQueue queue = new McAuthorityEventQueue(64);
        expectThrows(NullPointerException.class, () -> queue.offer(
                null, 0, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L
        ), "null event type");
        expectThrows(IllegalArgumentException.class, () -> queue.drainTo(NOOP_CONSUMER, -1), "negative drain");
        check(queue.acceptedCount() == 0L && queue.consumedCount() == 0L, "invalid input created debt");
    }

    private static void preservesEmptyFullAndWrapSemantics() {
        McAuthorityEventQueue queue = new McAuthorityEventQueue(64);
        McAuthorityTestSupport.PatternConsumer consumer = new McAuthorityTestSupport.PatternConsumer(0L);
        check(!queue.poll(consumer), "empty queue returned an event");

        for (long value = 0L; value < 64L; value++) {
            check(offerPattern(queue, value), "bounded queue rejected available capacity");
        }
        check(queue.depth() == 64L, "full queue depth mismatch");
        check(!offerPattern(queue, 64L), "full queue accepted an event");
        check(queue.overflowCount() == 1L, "overflow counter mismatch");
        check(queue.drainTo(consumer, 64) == 64, "full queue drain mismatch");

        long value = 64L;
        for (int round = 0; round < 256; round++) {
            for (int i = 0; i < 64; i++) check(offerPattern(queue, value++), "wrap offer failed");
            check(queue.drainTo(consumer, 64) == 64, "wrap drain failed");
        }
        check(queue.depth() == 0L, "wrap test left queue debt");
        check(queue.acceptedCount() == consumer.count(), "accepted/consumed conservation failed");
    }

    private static void releasesSlotWhenConsumerFails() {
        McAuthorityEventQueue queue = new McAuthorityEventQueue(64);
        check(offerPattern(queue, 7L), "fault setup offer failed");
        expectThrows(IllegalStateException.class, () -> queue.poll((
                sequence, nanos, threadId, type, flags, subject, secondary,
                payload0, payload1, payload2, payload3, payload4, payload5
        ) -> {
            throw new IllegalStateException("injected consumer failure");
        }), "consumer failure");
        check(queue.depth() == 0L, "consumer exception leaked a slot");
        check(offerPattern(queue, 8L), "queue did not recover its released slot");
        McAuthorityTestSupport.PatternConsumer consumer = new McAuthorityTestSupport.PatternConsumer(1L);
        check(queue.poll(consumer), "post-failure event unavailable");
        check(queue.depth() == 0L, "post-failure queue debt");
    }
}
