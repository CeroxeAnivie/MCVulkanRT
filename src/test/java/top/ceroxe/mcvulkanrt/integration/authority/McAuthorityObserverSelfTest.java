package top.ceroxe.mcvulkanrt.integration.authority;

/** Host-only G2 transport, fault, threading, allocation, and throughput gate. */
public final class McAuthorityObserverSelfTest {
    private McAuthorityObserverSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        long started = System.nanoTime();
        McAuthorityQueueSelfTestCases.runAll();
        McAuthorityObserverAuditSelfTestCases.runAll();
        McAuthorityQueueConcurrencySelfTestCases.PerformanceSample performance =
                McAuthorityQueueConcurrencySelfTestCases.runAll();
        long totalNanos = System.nanoTime() - started;
        System.out.printf(
                "G2_HOST_PASS events=%d elapsedNanos=%d eventsPerSecond=%d allocatedBytes=%d logicalEventBytes=%d storedEventBytes=%d totalNanos=%d%n",
                performance.events(),
                performance.elapsedNanos(),
                performance.eventsPerSecond(),
                performance.allocatedBytes(),
                McAuthorityEventQueue.LOGICAL_EVENT_BYTES,
                McAuthorityEventQueue.STORED_EVENT_BYTES,
                totalNanos
        );
    }
}
