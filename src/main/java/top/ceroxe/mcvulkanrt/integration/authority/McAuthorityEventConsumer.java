package top.ceroxe.mcvulkanrt.integration.authority;

/** Allocation-free primitive consumer used by the G2 transport. */
@FunctionalInterface
public interface McAuthorityEventConsumer {
    void accept(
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
    );
}
