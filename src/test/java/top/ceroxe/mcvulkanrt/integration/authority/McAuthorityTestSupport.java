package top.ceroxe.mcvulkanrt.integration.authority;

final class McAuthorityTestSupport {
    private McAuthorityTestSupport() {
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static <T extends Throwable> void expectThrows(Class<T> expected, Runnable action, String message) {
        try {
            action.run();
        } catch (Throwable actual) {
            if (expected.isInstance(actual)) return;
            throw new AssertionError(message + ": unexpected " + actual, actual);
        }
        throw new AssertionError(message + ": no exception");
    }

    static boolean offerPattern(McAuthorityEventQueue queue, long value) {
        return queue.offer(
                McAuthorityEventType.BLOCK_STATE_CHANGED,
                (int) value,
                value,
                value ^ 0x1357_9BDF_2468_ACE0L,
                value + 1L,
                value + 2L,
                value + 3L,
                value + 4L,
                value + 5L,
                value + 6L
        );
    }

    static final class PatternConsumer implements McAuthorityEventConsumer {
        private long expectedSequence;
        private long count;

        PatternConsumer(long expectedSequence) {
            this.expectedSequence = expectedSequence;
        }

        @Override
        public void accept(
                long sequence,
                long monotonicNanos,
                long producerThreadId,
                int eventType,
                int flags,
                long subject,
                long secondary,
                long payload0,
                long payload1,
                long payload2,
                long payload3,
                long payload4,
                long payload5
        ) {
            check(sequence == expectedSequence++, "queue sequence changed or skipped");
            check(monotonicNanos > 0L, "missing monotonic timestamp");
            check(producerThreadId > 0L, "missing producer thread id");
            check(eventType == McAuthorityEventType.BLOCK_STATE_CHANGED.id(), "event type was torn");
            check(flags == (int) subject, "flags were torn");
            check(secondary == (subject ^ 0x1357_9BDF_2468_ACE0L), "secondary was torn");
            check(payload0 == subject + 1L, "payload0 was torn");
            check(payload1 == subject + 2L, "payload1 was torn");
            check(payload2 == subject + 3L, "payload2 was torn");
            check(payload3 == subject + 4L, "payload3 was torn");
            check(payload4 == subject + 5L, "payload4 was torn");
            check(payload5 == subject + 6L, "payload5 was torn");
            count++;
        }

        long count() {
            return count;
        }
    }
}
